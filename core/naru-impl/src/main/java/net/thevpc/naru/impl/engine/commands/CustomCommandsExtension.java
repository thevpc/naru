package net.thevpc.naru.impl.engine.commands;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruSessionExtension;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.text.NMsg;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Discovers OpenCode-compatible custom commands at session open and registers one slash
 * directive per command. Runs on session start in the default registry configuration.
 */
public class CustomCommandsExtension implements NaruSessionExtension {

    public static final String NAME = "custom-commands";
    private Map<String, CustomCommand> commands = new LinkedHashMap<>();
    private NaruSession session;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int order() {
        return 300;
    }

    @Override
    public void open(NaruSession session) {
        this.session = session;
        reload();
    }

    @Override
    public void onSessionDirChanged(NaruSession session, net.thevpc.nuts.io.NPath oldDir,
                                    net.thevpc.nuts.io.NPath newDir) {
        this.session = session;
        reload();
    }

    public void reload() {
        if (session == null) return;
        Map<String, CustomCommand> discovered = CustomCommands.discover(session);
        this.commands = new LinkedHashMap<>(discovered);
        session.registry().registerDirective(new NaruCommandsDirective(this));
        for (CustomCommand cmd : discovered.values()) {
            if ("commands".equals(cmd.name())) continue;
            session.registry().registerDirective(new CustomCommandDirective(cmd));
        }
    }

    public Map<String, CustomCommand> commands() {
        return Collections.unmodifiableMap(commands);
    }

    /** The built-in /commands directive: list and reload discovered commands. */
    public static class NaruCommandsDirective extends NaruDirectiveBase {
        private final CustomCommandsExtension extension;

        public NaruCommandsDirective(CustomCommandsExtension extension) {
            super("commands", "command", "list custom slash commands");
            this.extension = extension;
            register(new AbstractSubCommand("list", net.thevpc.nuts.text.NText.ofPlain("list discovered custom commands"),
                    new SubCommandHelp("", "list custom commands from the project and global directories")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    Map<String, CustomCommand> all = extension.commands();
                    if (all.isEmpty()) {
                        context.outln(NMsg.ofC("No custom commands."));
                        return NaruStmtResult.ofSuccess();
                    }
                    all.values().stream()
                            .sorted(java.util.Comparator.comparing(CustomCommand::name))
                            .forEach(c -> {
                                StringBuilder sb = new StringBuilder("/").append(c.name());
                                if (!net.thevpc.nuts.util.NBlankable.isBlank(c.description())) {
                                    sb.append(" — ").append(c.description());
                                }
                                if (!net.thevpc.nuts.util.NBlankable.isBlank(c.agent())) {
                                    sb.append(" [agent=").append(c.agent()).append("]");
                                }
                                if (!net.thevpc.nuts.util.NBlankable.isBlank(c.model())) {
                                    sb.append(" [model=").append(c.model()).append("]");
                                }
                                context.outln(NMsg.ofC("%s", sb));
                            });
                    return NaruStmtResult.ofSuccess();
                }
            });
            register(new AbstractSubCommand("reload", net.thevpc.nuts.text.NText.ofPlain("reload custom commands"),
                    new SubCommandHelp("", "re-scan command directories and file contents")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    extension.reload();
                    context.outln(NMsg.ofC("Reloaded %d custom command(s).", extension.commands().size()));
                    return NaruStmtResult.ofSuccess();
                }
            });
            noCommand("list");
        }
    }
}
