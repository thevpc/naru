package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruSource;
import net.thevpc.nuts.io.NPath;

import java.util.ArrayList;
import java.util.List;

/**
 * Discovers OpenCode-compatible instruction files ({@code AGENTS.md}, with the per-directory
 * {@code CLAUDE.md} fallback) without changing NARU's native {@code .naru/agent} mechanism.
 *
 * <p>Order follows OpenCode: the global file first, then directory files from the task's
 * working directory up to the session root (nearest first). Each directory contributes at most
 * one file; a present {@code AGENTS.md} shadows {@code CLAUDE.md} there.
 */
public final class AgentsInstructions {

    public enum Scope {
        GLOBAL,
        PROJECT,
        FOLDER
    }

    public record Instruction(NPath file, Scope scope, NaruSource source) {
    }

    private AgentsInstructions() {
    }

    public static List<Instruction> discover(NPath userHome, NPath configHome,
                                             NPath sessionDir, NPath workingDir) {
        List<Instruction> out = new ArrayList<>();
        if (userHome != null) {
            NPath global = globalFile(userHome, configHome);
            if (global != null) {
                out.add(new Instruction(global, Scope.GLOBAL, NaruSource.USER_HOME));
            }
        }
        if (sessionDir == null) {
            return out;
        }
        NPath root = sessionDir.toAbsolute().normalize();
        NPath wd = workingDir == null ? root : workingDir.toAbsolute(root).normalize();
        if (wd.equals(root) || wd.startsWith(root)) {
            NPath p = wd;
            while (p != null) {
                NPath file = pickInDirectory(p);
                if (file != null) {
                    boolean atRoot = p.equals(root);
                    out.add(new Instruction(file, atRoot ? Scope.PROJECT : Scope.FOLDER,
                            atRoot ? NaruSource.PROJECT : NaruSource.FOLDER));
                }
                if (p.equals(root)) {
                    break;
                }
                p = p.parent();
                if (p != null && !p.startsWith(root) && !p.equals(root)) {
                    break;
                }
            }
        } else {
            NPath file = pickInDirectory(root);
            if (file != null) {
                out.add(new Instruction(file, Scope.PROJECT, NaruSource.PROJECT));
            }
        }
        return out;
    }

    private static NPath globalFile(NPath userHome, NPath configHome) {
        NPath base = configHome == null || configHome.toString().isBlank()
                ? userHome.resolve(".config")
                : configHome;
        NPath absolute = base.resolve("opencode").resolve("AGENTS.md");
        if (absolute.isRegularFile()) {
            return absolute;
        }
        NPath claude = userHome.resolve(".claude").resolve("CLAUDE.md");
        return claude.isRegularFile() ? claude : null;
    }

    private static NPath pickInDirectory(NPath directory) {
        NPath agents = directory.resolve("AGENTS.md");
        if (agents.isRegularFile()) {
            return agents;
        }
        NPath claude = directory.resolve("CLAUDE.md");
        return claude.isRegularFile() ? claude : null;
    }
}
