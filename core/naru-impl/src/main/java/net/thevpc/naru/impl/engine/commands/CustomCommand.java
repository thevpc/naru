package net.thevpc.naru.impl.engine.commands;

/** One OpenCode-compatible custom slash command. */
public record CustomCommand(
        String name,
        String description,
        String template,
        String agent,
        String model,
        Boolean subagent,
        String source
) {
    public boolean runsAsSubagent() {
        return Boolean.TRUE.equals(subagent);
    }
}
