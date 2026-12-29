package net.thevpc.naru.api.spawn;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAccessPolicy;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruPrincipal;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.access.NaruSubject;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.nuts.util.NBlankable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Applies an {@link NaruAgentProfile}'s permission table to the session access policy.
 *
 * <p>OpenCode agent profiles can allow, deny or ask per tool/action and per resource pattern
 * (e.g. {@code edit: deny} or {@code bash: {"git push*": ask}}). Applying them as access
 * policy rules scoped to the agent's own actor gives fine-grained enforcement in every
 * domain (file write paths, shell commands, URLs, tools, MCP tools), in addition to the
 * coarse tag revocation used by commands. Rules are re-applied from a stable source per
 * profile, so reloading a profile replaces its previous rules rather than accumulating them.
 */
public final class NaruAgentPermissions {

    private NaruAgentPermissions() {
    }

    public static String source(NaruAgentProfile profile) {
        return "agent-profile:" + (profile == null ? "" : profile.name());
    }

    /**
     * The actor a profile runs as. Owner is inherited from the current actor (a user or the
     * owning user of a parent agent) so the agent acts on behalf of the same principal.
     */
    public static NaruActor actorFor(NaruSession session, NaruAgentProfile profile, NaruActor inherited) {
        if (session == null || profile == null || NBlankable.isBlank(profile.name())) {
            return inherited;
        }
        NaruPrincipal owner = null;
        if (inherited != null) {
            owner = inherited.isAgent() ? inherited.owner() : inherited.principal();
        }
        if (owner == null && session.userActor() != null) {
            owner = session.userActor().principal();
        }
        return NaruActor.agent(profile.name(), owner);
    }

    /** Install (or refresh) the profile's scoped rules on the session policy. */
    public static void apply(NaruSession session, NaruAgentProfile profile) {
        if (session == null || profile == null || session.accessPolicy() == null) {
            return;
        }
        NaruAccessPolicy policy = session.accessPolicy();
        String src = source(profile);
        policy.removeRules(src);
        List<NaruPermissionRule> rules = rules(profile);
        // Keep document order: OpenCode permission maps are ordered rules where an early
        // specific rule (bash "git push*": ask) precedes a later broad one ("*": allow).
        for (NaruPermissionRule rule : rules) {
            policy.putRule(rule);
        }
    }

    /** The rules a profile contributes, in document order (package visible for tests). */
    public static List<NaruPermissionRule> rules(NaruAgentProfile profile) {
        List<NaruPermissionRule> out = new ArrayList<>();
        if (profile == null || profile.permissions() == null || profile.name() == null) {
            return out;
        }
        String src = source(profile);
        String actorId = profile.name();
        int index = 0;
        for (NaruAgentProfile.Permission p : profile.permissions()) {
            if (p == null || NBlankable.isBlank(p.action())) continue;
            NaruAccessEffect effect = effectOf(p.effect());
            String actionToken = p.action().trim();
            String a = actionToken.toLowerCase(Locale.ROOT);
            List<String> resources = expandResources(p.resource());
            if (a.equals("*") || a.equals("all")) {
                NaruPermissionRule rule = new NaruPermissionRule()
                        .id("agent-" + safe(profile.name()) + "-" + (index++))
                        .resourceType(null)
                        .patterns(resources)
                        .actions(new LinkedHashSet<>())
                        .subjects(NaruSubject.actor(actorId))
                        .actorKind(net.thevpc.naru.api.access.NaruActorKind.AGENT)
                        .effect(effect)
                        .source(src)
                        .description("agent " + profile.name() + ": " + p.action() + " " + p.resource());
                out.add(rule);
                continue;
            }
            List<ResourceMapping> mappings = mappingsFor(a, actionToken);
            if (mappings.isEmpty()) {
                mappings = List.of(new ResourceMapping(NaruResourceType.TOOL, Set.of(NaruAction.CALL)));
            }
            for (ResourceMapping mapping : mappings) {
                NaruPermissionRule rule = new NaruPermissionRule()
                        .id("agent-" + safe(profile.name()) + "-" + (index++))
                        .resourceType(mapping.type())
                        .patterns(resources)
                        .actions(mapping.actions())
                        .subjects(NaruSubject.actor(actorId))
                        .actorKind(net.thevpc.naru.api.access.NaruActorKind.AGENT)
                        .effect(effect)
                        .source(src)
                        .description("agent " + profile.name() + ": " + p.action() + " " + p.resource());
                out.add(rule);
            }
        }
        return out;
    }

    private static NaruAccessEffect effectOf(String effect) {
        if (effect == null) return NaruAccessEffect.ASK;
        return switch (effect.trim().toLowerCase(Locale.ROOT)) {
            case "allow", "allowed", "permit" -> NaruAccessEffect.ALLOW;
            case "deny", "denied", "forbid", "block" -> NaruAccessEffect.DENY;
            default -> NaruAccessEffect.ASK;
        };
    }

    private static List<String> expandResources(String resource) {
        if (NBlankable.isBlank(resource)) return List.of();
        String r = resource.trim();
        if (r.equals("*") || r.equals("**")) return List.of();
        return List.of(r);
    }

    private record ResourceMapping(NaruResourceType type, Set<NaruAction> actions) {
    }

    private static List<ResourceMapping> mappingsFor(String a, String original) {
        List<ResourceMapping> out = new ArrayList<>();
        switch (a) {
            case "edit", "write", "patch", "create", "delete" -> {
                Set<NaruAction> actions = new LinkedHashSet<>();
                actions.add(NaruAction.WRITE);
                actions.add(NaruAction.CREATE);
                actions.add(NaruAction.APPEND);
                actions.add(NaruAction.DELETE);
                out.add(new ResourceMapping(NaruResourceType.FILE, actions));
                out.add(new ResourceMapping(NaruResourceType.DIR, actions));
            }
            case "read", "glob", "grep", "list", "ls" -> {
                Set<NaruAction> actions = new LinkedHashSet<>();
                actions.add(NaruAction.READ);
                actions.add(NaruAction.LIST);
                out.add(new ResourceMapping(NaruResourceType.FILE, actions));
                out.add(new ResourceMapping(NaruResourceType.DIR, actions));
            }
            case "bash", "shell", "sh", "exec", "execute" -> {
                Set<NaruAction> actions = new LinkedHashSet<>();
                actions.add(NaruAction.EXECUTE);
                out.add(new ResourceMapping(NaruResourceType.SHELL, actions));
                out.add(new ResourceMapping(NaruResourceType.PROCESS, actions));
            }
            case "webfetch", "webfetchurl", "web_fetch", "web-fetch", "fetch", "web", "websearch", "web_search", "web-search", "search" -> {
                Set<NaruAction> actions = new LinkedHashSet<>();
                actions.add(NaruAction.FETCH);
                out.add(new ResourceMapping(NaruResourceType.URL, actions));
            }
            case "mcp" -> {
                Set<NaruAction> actions = new LinkedHashSet<>();
                actions.add(NaruAction.CALL);
                out.add(new ResourceMapping(NaruResourceType.MCP_TOOL, actions));
            }
            case "todowrite", "todoread", "plan" -> {
                // planning tools are ordinary tools in NARU
                out.add(new ResourceMapping(NaruResourceType.TOOL, Set.of(NaruAction.CALL)));
            }
            default -> {
                if (a.startsWith("mcp_") || a.startsWith("mcp-")) {
                    out.add(new ResourceMapping(NaruResourceType.MCP_TOOL, Set.of(NaruAction.CALL)));
                } else if (a.startsWith("tool:")) {
                    out.add(new ResourceMapping(NaruResourceType.TOOL, Set.of(NaruAction.CALL)));
                } else {
                    out.add(new ResourceMapping(NaruResourceType.TOOL, Set.of(NaruAction.CALL)));
                }
            }
        }
        return out;
    }

    /**
     * Coarse tag revocations for broad deny rules. Scoped rules (e.g. deny only
     * {@code git push*}) do not revoke an entire tool tag; they are enforced by the
     * policy rules installed above.
     */
    public static List<String> revokedTags(NaruAgentProfile profile) {
        Set<String> out = new LinkedHashSet<>();
        if (profile == null || profile.permissions() == null) return List.of();
        for (NaruAgentProfile.Permission p : profile.permissions()) {
            if (p == null || p.action() == null || !"deny".equalsIgnoreCase(p.effect())) continue;
            String r = p.resource();
            if (!NBlankable.isBlank(r) && !r.trim().equals("*") && !r.trim().equals("**")) continue;
            String a = p.action().trim().toLowerCase(Locale.ROOT);
            switch (a) {
                case "edit", "write", "patch" -> out.add("write");
                case "shell", "bash", "exec", "execute" -> out.add("exec");
                case "webfetch", "websearch", "web", "fetch", "search" -> out.add("network");
                case "read", "glob", "grep", "list" -> out.add("fs");
                default -> {
                    // tool-specific exclusions are covered by the policy rule for the actor
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * Tool names scoped to a generic action such as {@code "web_fetch"} or
     * {@code "mcp_server_tool"} so the command can exclude just that tool from its
     * spawned task instead of revoking a whole tag.
     */
    public static List<String> excludedTools(NaruAgentProfile profile) {
        Set<String> out = new LinkedHashSet<>();
        if (profile == null || profile.permissions() == null) return List.of();
        for (NaruAgentProfile.Permission p : profile.permissions()) {
            if (p == null || p.action() == null || !"deny".equalsIgnoreCase(p.effect())) continue;
            String r = p.resource();
            if (!NBlankable.isBlank(r) && !r.trim().equals("*") && !r.trim().equals("**")) continue;
            String a = p.action().trim().toLowerCase(Locale.ROOT);
            if (a.contains("_") || a.startsWith("mcp-")) {
                out.add(p.action().trim());
            }
        }
        return List.copyOf(out);
    }

    private static String safe(String s) {
        return s.replaceAll("[^A-Za-z0-9._-]+", "_");
    }
}
