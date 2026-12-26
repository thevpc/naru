package net.thevpc.naru.ext.tools.perm;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessPolicy;
import net.thevpc.naru.api.access.NaruAccessRequest;
import net.thevpc.naru.api.access.NaruAccessTrace;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.registry.NaruDirectiveCallContext;
import net.thevpc.naru.api.registry.NaruDirectiveProviderBase;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NListContainerElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.text.NTextBuilder;
import net.thevpc.nuts.util.NBlankable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code /permission} — read and edit the session's access policy.
 *
 * <p>This is a human directive, not a model tool: changing what an agent may do
 * should not be something the agent can do to itself. The model-facing side of
 * this feature is deliberately narrower — listing and checking ({@code
 * permission_list}, {@code permission_check}) — while granting and revoking live
 * here and, for a model that holds the {@code perm} tag, in the two mutators that
 * are gated behind it.
 */
public class NaruPermissionsDirectiveProvider extends NaruDirectiveProviderBase {

    static final String USAGE_ADD =
            "usage: /permission add <id> [--type=file|dir|tool|directive|url|shell|model|*] "
                    + "[--pattern=g[,g...]] [--actions=r,w,x] [--subjects=user:a,group:b,agent,*] "
                    + "[--kind=user|agent|system] [--effect=allow|deny|ask] [--index=N] [--desc=...]";
    static final String USAGE_MOVE =
            "usage: /permission move <id> --index=N | --before=id | --after=id";

    public NaruPermissionsDirectiveProvider() {
        super("permissions");
        this.registerDirective(new NaruPermissionDirective());
        this.registerDirective(new NaruApprovalDirective());
    }

    public static class NaruPermissionDirective extends NaruDirectiveBase {

        public NaruPermissionDirective() {
            super("permission", "permissions", "list and edit access-control rules");
            noCommand("list");
            register(new AbstractSubCommand("list", NText.ofPlain("list the rules in evaluation order")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    Parsed p = parse(cmdLine);
                    NaruAccessPolicy policy = policy(context);
                    String source = p.one("source");
                    List<NaruPermissionRule> rules = source == null ? policy.rules() : policy.rules(source);
                    if (rules.isEmpty()) {
                        log(context, NMsg.ofP("no rules"
                                + (source == null ? "" : " for source " + source)
                                + " (default " + policy.defaultEffect().name().toLowerCase() + ")"));
                        return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                    }
                    context.outln(rules.size()+" rule(s), default "+policy.defaultEffect().name().toLowerCase()).append(":");
                    int i = 1;
                    for (NaruPermissionRule r : rules) {
                        context.outln("  "+(i++)+". "+NaruPermissionsUtil.describeRule(r));
                    }
                    return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                }
            });
            register(new AbstractSubCommand("add", NText.ofPlain("add or replace a rule (kept in the session)")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    Parsed p = parse(cmdLine);
                    String id = ruleId(p);
                    if (id == null) {
                        return fail(context, USAGE_ADD);
                    }
                    NaruAccessPolicy policy = policy(context);
                    policy.putRule(buildRule(id, p, null));
                    applyIndex(policy, id, p);
                    log(context, NMsg.ofC("rule added: %s", NaruPermissionsUtil.describeRule(policy.rule(id).get())));
                    return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                }
            });
            register(new AbstractSubCommand("update", NText.ofPlain("change fields of an existing rule in place")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    Parsed p = parse(cmdLine);
                    String id = ruleId(p);
                    if (id == null) {
                        return fail(context, "usage: /permission update <id> [--effect=...] [--actions=...] ...");
                    }
                    NaruAccessPolicy policy = policy(context);
                    NaruPermissionRule existing = policy.rule(id).orNull();
                    if (existing == null) {
                        return fail(context, "no such rule '" + id + "'");
                    }
                    policy.putRule(buildRule(id, p, existing));
                    applyIndex(policy, id, p);
                    log(context, NMsg.ofC("rule updated: %s", NaruPermissionsUtil.describeRule(policy.rule(id).get())));
                    return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                }
            });
            register(new AbstractSubCommand("remove", NText.ofPlain("remove a rule by id")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    Parsed p = parse(cmdLine);
                    String id = ruleId(p);
                    if (id == null) {
                        return fail(context, "usage: /permission remove <id>");
                    }
                    boolean removed = policy(context).removeRule(id);
                    log(context, NMsg.ofP(removed ? "rule removed: " + id : "no such rule: " + id));
                    if (!removed) {
                        context.errln("no such rule '" + id + "'");
                    }
                    return removed
                            ? NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()))
                            : NaruStmtResult.ofError();
                }
            });
            register(new AbstractSubCommand("move", NText.ofPlain("change a rule's position (order is precedence)")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    Parsed p = parse(cmdLine);
                    String id = ruleId(p);
                    if (id == null) {
                        return fail(context, USAGE_MOVE);
                    }
                    NaruAccessPolicy policy = policy(context);
                    if (policy.rule(id).isEmpty()) {
                        return fail(context, "no such rule '" + id + "'");
                    }
                    if (p.one("index") == null && p.one("before") == null && p.one("after") == null) {
                        return fail(context, USAGE_MOVE);
                    }
                    applyIndex(policy, id, p);
                    log(context, NMsg.ofC("rule moved: %s", NaruPermissionsUtil.describeRule(policy.rule(id).get())));
                    return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                }
            });
            register(new AbstractSubCommand("default", NText.ofPlain("show or change the fallback effect")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    Parsed p = parse(cmdLine);
                    NaruAccessPolicy policy = policy(context);
                    String value = !p.args.isEmpty() ? p.args.get(0)
                            : (p.one("effect") != null ? p.one("effect") : p.one("default"));
                    if (NBlankable.isBlank(value)) {
                        log(context, NMsg.ofC("default effect: %s", policy.defaultEffect().name().toLowerCase()));
                    } else {
                        policy.defaultEffect(NaruPermissionsUtil.parseEffect(value));
                        log(context, NMsg.ofC("default effect set to %s", policy.defaultEffect().name().toLowerCase()));
                    }
                    return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                }
            });
            register(new AbstractSubCommand("check", NText.ofPlain("answer whether an action is allowed")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    return check0(context, parse(cmdLine), false);
                }
            });
            register(new AbstractSubCommand("explain", NText.ofPlain("check and show every rule that was weighed")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    return check0(context, parse(cmdLine), true);
                }
            });
            register(new AbstractSubCommand("doctor", NText.ofPlain("diagnose policy coverage and recent denials")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    return doctor(context);
                }
            });
        }
    }

    private static NaruStmtResult doctor(NaruDirectiveBase.SubCommandContext context) {
        net.thevpc.naru.api.agent.NaruSession session = context.task().session();
        NaruAccessPolicy policy = session.accessPolicy();
        NaruPermissionsExtension ext = session.registry()
                .extension(NaruPermissionsExtension.NAME, NaruPermissionsExtension.class).orNull();
        List<NaruPermissionRule> rules = policy.rules();
        Map<String, Integer> bySource = new java.util.TreeMap<>();
        java.util.Set<String> covered = new java.util.LinkedHashSet<>();
        for (NaruPermissionRule r : rules) {
            bySource.merge(String.valueOf(r.source()), 1, Integer::sum);
            if (r.resourceType() != null) {
                covered.add(r.resourceType().id());
            }
        }
        List<String> knownDomains = List.of("file", "dir", "url", "host", "tool", "directive", "model",
                "mcp-tool", "shell", "process", "env", "task", "session", "skill", "budget");
        List<String> unconfigured = new ArrayList<>();
        for (String domain : knownDomains) {
            if (!covered.contains(domain)) {
                unconfigured.add(domain);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("permissions doctor\n");
        sb.append("  extension: ").append(ext != null ? "installed" : "not installed").append('\n');
        sb.append("  default effect: ").append(policy.defaultEffect().name().toLowerCase()).append('\n');
        sb.append("  builtins: ")
                .append(NaruPermissionsExtension.isBuiltinsEnabled(session) ? "enabled" : "disabled").append('\n');
        sb.append("  rules: ").append(rules.size()).append(bySource.isEmpty() ? "" : " " + bySource).append('\n');
        NaruPermissionsRuleStore store = ext == null ? null : ext.store();
        if (store != null) {
            NPath file = store.projectFile();
            if (file != null) {
                sb.append("  project file: ").append(file)
                        .append(file.isRegularFile() ? " (present)" : " (missing)").append('\n');
            }
        }
        sb.append("  configured domains: ").append(covered).append('\n');
        sb.append("  unconfigured domains: ")
                .append(unconfigured.isEmpty() ? "(none)" : String.join(", ", unconfigured)).append('\n');
        List<NaruPermissionsExtension.DenialAudit> denials = ext == null
                ? List.of() : ext.recentDenials();
        sb.append("  recent denials: ").append(denials.size()).append('\n');
        int from = Math.max(0, denials.size() - 10);
        for (int i = from; i < denials.size(); i++) {
            NaruPermissionsExtension.DenialAudit d = denials.get(i);
            sb.append("    ").append(d.actor()).append(' ').append(d.action()).append(' ')
                    .append(d.resourceType()).append(' ').append(d.locator())
                    .append(" [").append(d.effect())
                    .append(d.ruleId() == null ? "" : " rule=" + d.ruleId()).append(']');
            if (!NBlankable.isBlank(d.reason())) {
                sb.append(" -- ").append(d.reason());
            }
            sb.append('\n');
        }
        context.outln(sb.toString().trim());
        return NaruStmtResult.ofSuccess(NElement.of(sb.toString()));
    }

    // ── shared parsing and evaluation ─────────────────────────────────────────

    private static NaruAccessPolicy policy(NaruDirectiveBase.SubCommandContext context) {
        return context.task().session().accessPolicy();
    }

    private static void log(NaruDirectiveBase.SubCommandContext context, NMsg msg) {
        context.outln(msg);
    }

    private static NaruStmtResult fail(NaruDirectiveBase.SubCommandContext context, String message) {
//        log(context, NMsg.ofStyledError(message));
//        return NaruStmtResult.ofError(message);
        context.errln(message);
        return NaruStmtResult.ofError();
    }

    private static String ruleId(Parsed p) {
        if (!p.args.isEmpty()) {
            return p.args.get(0);
        }
        return p.one("id");
    }

    private static void applyIndex(NaruAccessPolicy policy, String id, Parsed p) {
        if (p.one("index") != null) {
            policy.moveRule(id, Integer.parseInt(p.one("index")));
        } else if (p.one("before") != null) {
            policy.moveRuleBefore(id, p.one("before"));
        } else if (p.one("after") != null) {
            policy.moveRuleAfter(id, p.one("after"));
        }
    }

    /**
     * Builds a rule from the parsed options. When {@code base} is given the
     * fields it does not mention are inherited, so {@code update --effect=deny}
     * flips only the effect and leaves the pattern and subjects alone.
     */
    static NaruPermissionRule buildRule(String id, Parsed p, NaruPermissionRule base) {
        NaruPermissionRule r = base == null ? new NaruPermissionRule() : base;
        r = r.id(id);
        if (p.has("type")) {
            r = r.resourceType(NaruPermissionsUtil.parseResourceType(p.one("type")));
        }
        if (p.has("pattern")) {
            List<String> patterns = new ArrayList<>();
            for (String v : p.all("pattern")) {
                patterns.addAll(NaruPermissionsUtil.splitList(v));
            }
            r = r.patterns(patterns);
        }
        if (p.has("actions") || p.has("action")) {
            r = r.actions(NaruPermissionsUtil.parseActions(
                    p.one("actions") != null ? p.one("actions") : p.one("action")));
        }
        if (p.has("subjects") || p.has("subject")) {
            r = r.subjects(NaruPermissionsUtil.parseSubjects(
                    p.one("subjects") != null ? p.one("subjects") : p.one("subject")));
        }
        if (p.has("kind")) {
            r = r.actorKind(NaruPermissionsUtil.parseActorKind(p.one("kind")));
        }
        if (p.has("effect")) {
            r = r.effect(NaruPermissionsUtil.parseEffect(p.one("effect")));
        }
        if (p.has("desc")) {
            r = r.description(p.one("desc"));
        }
        if (base == null) {
            r = r.source(p.one("source") == null
                    ? NaruPermissionsExtension.SOURCE_SESSION
                    : p.one("source"));
        } else if (p.has("source")) {
            r = r.source(p.one("source"));
        }
        return r;
    }

    private static NaruAccessRequest request(NaruDirectiveBase.SubCommandContext context, Parsed p) {
        String locator = p.one("resource") != null
                ? p.one("resource")
                : (p.args.isEmpty() ? null : p.args.get(0));
        NaruResource resource = NaruPermissionsUtil.resourceOf(p.one("type"), locator);
        NaruAction action = p.one("action") == null ? NaruAction.ANY : NaruAction.parse(p.one("action"));
        NaruActor actor = p.one("actor") == null
                ? context.task().currentActor()
                : NaruPermissionsUtil.parseActor(p.one("actor"));
        return NaruAccessRequest.of(resource, action, actor).task(context.task());
    }

    static NaruStmtResult check0(NaruDirectiveBase.SubCommandContext context, Parsed p, boolean explain) {

        NaruAccessPolicy policy = policy(context);
        NaruAccessRequest request = request(context, p);
        NaruAccessDecision d = explain ? policy.explain(request) : policy.check(request);
        NTextBuilder sb = NTextBuilder.of();
        sb.append(d.requiresApproval() ? "ASK" : (d.allowed() ? "ALLOW" : "DENY"))
                .append(' ').append(request.resource().type().id())
                .append(' ').append(request.resource().locator())
                .append(' ').append(request.action().id())
                .append(" for ").append(request.actor());
        if (d.matchedRule().isPresent()) {
            sb.append("\n  matched: ").append(NaruPermissionsUtil.describeRule(d.matchedRule().get()));
        } else {
            sb.append("\n  matched: <default> (").append(d.effect().name().toLowerCase()).append(')');
        }
        if (!NBlankable.isBlank(d.reason())) {
            sb.append("\n  reason: ").append(d.reason());
        }
        if (explain) {
            for (NaruAccessTrace t : d.trace()) {
                sb.append("\n  ").append(t.matched() ? "MATCH " : "skip  ");
                if (t.rule() != null) {
                    sb.append(NaruPermissionsUtil.describeRule(t.rule()));
                }
                if (!NBlankable.isBlank(t.detail())) {
                    sb.append("  -- ").append(t.detail());
                }
            }
        }
        context.outln(sb.toString());
        // "check" is a question, so a denied answer is a failed statement a script can
        // branch on; "explain" is a report and always succeeds.
        return (!explain && !d.allowed()) ? NaruStmtResult.ofError() : NaruStmtResult.ofSuccess(NElement.of(sb.toString()));
    }

    public static class NaruApprovalDirective extends NaruDirectiveBase {

        public NaruApprovalDirective() {
            super("approval", "permission", "list, approve or deny pending access approvals");
            noCommand("list");
            register(new AbstractSubCommand("list", NText.ofPlain("list pending approval tickets")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    NaruApprovalsExtension ext = NaruApprovalsExtension.of(context.task().session());
                    if (ext == null) {
                        return fail(context, "the approvals extension is not installed");
                    }
                    List<net.thevpc.naru.api.access.NaruApprovalTicket> pending = ext.pending();
                    if (pending.isEmpty()) {
                        context.outln("no pending approvals");
                        return NaruStmtResult.ofSuccess(NElement.of(""));
                    }
                    context.outln(pending.size() + " pending approval(s):");
                    for (net.thevpc.naru.api.access.NaruApprovalTicket t : pending) {
                        context.outln("  " + t.id() + "  task=" + t.taskId() + "  "
                                + t.action().id() + " " + t.resourceType().id() + " " + t.locator()
                                + (t.actor() == null ? "" : "  actor=" + t.actor())
                                + (t.ruleId() == null ? "" : "  rule=" + t.ruleId()));
                    }
                    return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                }
            });
            register(new AbstractSubCommand("approve", NText.ofPlain("approve a pending ticket (once, or --always)")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    NaruApprovalsExtension ext = NaruApprovalsExtension.of(context.task().session());
                    if (ext == null) {
                        return fail(context, "the approvals extension is not installed");
                    }
                    String id = null;
                    boolean always = false;
                    while (cmdLine.hasNext()) {
                        String tok = cmdLine.next().get().image();
                        if ("--always".equals(tok)) {
                            always = true;
                        } else if (id == null) {
                            id = tok;
                        } else {
                            return fail(context, "usage: /approval approve <id> [--always]");
                        }
                    }
                    if (id == null) {
                        return fail(context, "usage: /approval approve <id> [--always]");
                    }
                    try {
                        net.thevpc.naru.api.access.NaruApprovalTicket t = ext.decide(id, true, always);
                        context.outln("approval " + t.id() + (always
                                ? " approved always" : " approved once (retry the action)"));
                        return NaruStmtResult.ofSuccess(t.toElement());
                    } catch (RuntimeException e) {
                        return fail(context, e.getMessage());
                    }
                }
            });
            register(new AbstractSubCommand("deny", NText.ofPlain("deny a pending ticket")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    NaruApprovalsExtension ext = NaruApprovalsExtension.of(context.task().session());
                    if (ext == null) {
                        return fail(context, "the approvals extension is not installed");
                    }
                    if (!cmdLine.hasNext()) {
                        return fail(context, "usage: /approval deny <id>");
                    }
                    String id = cmdLine.next().get().image();
                    try {
                        net.thevpc.naru.api.access.NaruApprovalTicket t = ext.decide(id, false, false);
                        context.outln("approval " + t.id() + " denied");
                        return NaruStmtResult.ofSuccess(t.toElement());
                    } catch (RuntimeException e) {
                        return fail(context, e.getMessage());
                    }
                }
            });
        }
    }

    static final class Parsed {
        final List<String> args = new ArrayList<>();
        final Map<String, List<String>> opts = new LinkedHashMap<>();

        void put(String key, String value) {
            opts.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        }

        boolean has(String key) {
            return opts.containsKey(key);
        }

        String one(String key) {
            List<String> l = opts.get(key);
            return l == null || l.isEmpty() ? null : l.get(l.size() - 1);
        }

        List<String> all(String key) {
            List<String> l = opts.get(key);
            return l == null ? List.of() : l;
        }

        /** Adapts a tool's argument map to the same shape the directive parses to. */
        static Parsed of(Map<String, NElement> args) {
            Parsed p = new Parsed();
            if (args != null) {
                for (Map.Entry<String, NElement> e : args.entrySet()) {
                    NElement v = e.getValue();
                    if (v == null) {
                        continue;
                    }
                    if (v instanceof NListContainerElement) {
                        StringBuilder sb = new StringBuilder();
                        for (NElement o : ((NListContainerElement) v).children()) {
                            if (sb.length() > 0) {
                                sb.append(',');
                            }
                            sb.append(o.asStringValue().orNull());
                        }
                        p.put(e.getKey(), sb.toString());
                    } else {
                        // the option strings are what the command line would have
                        // produced, so a scalar element must contribute its value:
                        // String.valueOf(element) hands parseEffect the TSON text
                        // '"deny"' and the rule is refused as an unknown effect
                        p.put(e.getKey(), NaruTaskConfig.toText(v));
                    }
                }
            }
            return p;
        }
    }

    static Parsed parse(NCmdLine cmdLine) {
        Parsed p = new Parsed();
        while (!cmdLine.isEmpty()) {
            String img = cmdLine.next().get().image();
            if (img.startsWith("--")) {
                String body = img.substring(2);
                int eq = body.indexOf('=');
                if (eq >= 0) {
                    p.put(body.substring(0, eq), body.substring(eq + 1));
                } else {
                    String value = "true";
                    if (!cmdLine.isEmpty()) {
                        String next = cmdLine.peek().get().image();
                        if (!next.startsWith("--")) {
                            value = next;
                            cmdLine.next();
                        }
                    }
                    p.put(body, value);
                }
            } else {
                p.args.add(img);
            }
        }
        return p;
    }
}
