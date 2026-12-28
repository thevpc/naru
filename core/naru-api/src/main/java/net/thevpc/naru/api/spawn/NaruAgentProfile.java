package net.thevpc.naru.api.spawn;

import net.thevpc.nuts.io.NPath;

import java.util.List;

/**
 * One OpenCode-compatible agent profile discovered from {@code .opencode/agents/**}{@code .md}
 * or the global {@code ~/.config/opencode/agents}.
 *
 * <p>The markdown body (or an explicit frontmatter {@code system}) is the agent's system
 * prompt. {@code mode} is {@code primary}, {@code subagent}, or {@code all}. Permission
 * entries are kept in document order so a later rule can refine an earlier one.
 */
public record NaruAgentProfile(
        String name,
        String description,
        String mode,
        String model,
        String system,
        boolean hidden,
        List<Permission> permissions,
        NPath source
) {
    public record Permission(String action, String resource, String effect) {
    }

    public boolean isSubagent() {
        return "subagent".equalsIgnoreCase(mode);
    }

    public boolean isPrimary() {
        return mode == null || mode.isBlank() || "primary".equalsIgnoreCase(mode)
                || "all".equalsIgnoreCase(mode);
    }

    public boolean canRunAsSubagent() {
        return "subagent".equalsIgnoreCase(mode) || "all".equalsIgnoreCase(mode);
    }
}
