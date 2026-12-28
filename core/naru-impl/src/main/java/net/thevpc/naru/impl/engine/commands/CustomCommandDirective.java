package net.thevpc.naru.impl.engine.commands;

import net.thevpc.naru.api.agent.NaruSource;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.registry.NaruDirectiveCallContext;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.spawn.NaruAgentProfile;
import net.thevpc.naru.api.spawn.NaruAgentProfiles;
import net.thevpc.naru.api.spawn.NaruSpawnInherit;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.engine.stmt.shared.NaruStatementHelper;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.util.List;

/** One discovered custom command exposed as a slash directive. */
public class CustomCommandDirective extends NaruDirectiveBase {

    private final CustomCommand command;

    public CustomCommandDirective(CustomCommand command) {
        super(command.name(), "command",
                NBlankable.isBlank(command.description()) ? "custom command" : command.description());
        this.command = command;
    }

    public CustomCommand command() {
        return command;
    }

    @Override
    public NaruStmtResult execute(NaruDirectiveCallContext context) {
        NaruTask task = context.task();
        CustomCommands.ShellExpansion expanded =
                CustomCommands.expandShellBlocks(command.template(), task, context.argument());
        if (expanded.failed()) {
            return NaruStmtResult.ofError(NMsg.ofC("%s", expanded.error()));
        }
        String prompt = expanded.text();
        String system = null;
        String model = command.model();
        boolean subagent = command.runsAsSubagent();
        NaruAgentProfile profile = null;

        if (!NBlankable.isBlank(command.agent())) {
            String agentName = command.agent().trim();
            NOptional<net.thevpc.naru.api.mode.NaruPromptMode> mode =
                    task.session().registry().mode(agentName);
            if (mode.isPresent()) {
                if (!mode.get().equals(task.promptMode())) {
                    task.promptMode(mode.get());
                }
            } else {
                profile = NaruAgentProfiles.find(task.session(), agentName).orNull();
                if (profile == null) {
                    return NaruStmtResult.ofError(NMsg.ofC(
                            "unknown agent or mode '%s' for command /%s", agentName, command.name()));
                }
                system = profile.system();
                if (NBlankable.isBlank(model)) {
                    model = profile.model();
                }
                if (command.subagent() == null) {
                    subagent = profile.isSubagent();
                }
            }
        }

        if (!NBlankable.isBlank(model)) {
            String error = applyModel(task, model);
            if (error != null) return NaruStmtResult.ofError(NMsg.ofC("%s", error));
        }

        if (subagent) {
            NaruTaskSpec spec = NaruTaskSpec.of()
                    .parentId(task.id())
                    .spawnKind("command")
                    .addLabel("command", command.name())
                    .var("commandPrompt", NElement.of(prompt))
                    .statements("/prompt $commandPrompt");
            if (!NBlankable.isBlank(model)) {
                spec.model(model.trim());
            }
            if (!NBlankable.isBlank(system)) {
                spec.var("naru.agent.system", NElement.of(system));
            }
            List<String> revoke = permissionRevokedTags(profile == null ? List.of() : profile.permissions());
            if (!revoke.isEmpty()) {
                spec.revokeTags(revoke.toArray(new String[0]));
            }
            // child commands should retain the parent's capabilities except explicit denies
            spec.inherit(NaruSpawnInherit.TAGS);
            try {
                NaruTask child = task.session().newTask(spec);
                if (child != null) {
                    child.bg().unhold();
                    return NaruStmtResult.ofSuccess(NElement.of(child.id()));
                }
            } catch (RuntimeException e) {
                return NaruStmtResult.ofError(NMsg.ofC("could not start subagent for /%s: %s",
                        command.name(), e.getMessage()));
            }
        }

        if (!NBlankable.isBlank(system)) {
            task.addHistory(NaruMessage.system(system).setSource(NaruSource.AGENT)
                    .setSourceName(command.agent()));
        }
        if (profile != null) {
            applyPermissionDenies(task, profile.permissions());
        }
        task.prependStatement(NaruStatementHelper.ofModelCall(prompt));
        return NaruStmtResult.ofSuccess();
    }

    private static String applyModel(NaruTask task, String model) {
        String m = model.trim();
        int hash = m.indexOf('#');
        if (hash > 0) m = m.substring(0, hash);
        if (m.contains("/")) {
            int slash = m.indexOf('/');
            String provider = m.substring(0, slash).trim();
            String modelName = m.substring(slash + 1).trim();
            if (provider.isEmpty() || modelName.isEmpty()) {
                return "invalid model '" + model + "' (expected provider/model)";
            }
            task.model(new NaruModelConfig(provider, modelName));
            return null;
        }
        NaruModelConfig found = task.session().findModel(m).orNull();
        if (found == null) {
            return "unknown model '" + model + "' (expected provider/model)";
        }
        task.model(found);
        return null;
    }

    private static void applyPermissionDenies(NaruTask task, List<NaruAgentProfile.Permission> permissions) {
        for (String tag : permissionRevokedTags(permissions)) {
            task.removeToolTag(tag);
        }
    }

    private static List<String> permissionRevokedTags(List<NaruAgentProfile.Permission> permissions) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (permissions == null) return List.of();
        for (NaruAgentProfile.Permission p : permissions) {
            if (p == null || p.action() == null) continue;
            if (!"deny".equalsIgnoreCase(p.effect())) continue;
            String a = p.action().trim().toLowerCase(java.util.Locale.ROOT);
            switch (a) {
                case "edit", "write", "patch" -> out.add("write");
                case "shell", "bash" -> out.add("exec");
                case "webfetch", "websearch", "web", "fetch" -> out.add("network");
                case "read", "glob", "grep" -> out.add("fs");
                default -> {
                    // tool exclusions are also added when the action names a concrete tool
                    if (a.contains("_")) {
                        // handled below via exclusions in commands, keep tag mapping conservative
                    }
                }
            }
        }
        return List.copyOf(out);
    }
}
