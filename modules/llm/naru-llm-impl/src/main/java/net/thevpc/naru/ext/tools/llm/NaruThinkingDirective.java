package net.thevpc.naru.ext.tools.llm;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.naru.api.model.NaruThinkingPolicy;
import net.thevpc.naru.api.model.NaruThinkingPresets;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingResolver;
import net.thevpc.naru.api.model.NaruThinkingSetting;
import net.thevpc.naru.api.model.NaruThinkingSupport;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.cmdline.NArg;
import net.thevpc.nuts.cmdline.NArgCompleteCandidate;
import net.thevpc.nuts.cmdline.NArgCompletePosition;
import net.thevpc.nuts.cmdline.NArgCompleteResult;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code /thinking}: inspects and changes the neutral thinking setting.
 *
 * <pre>
 * /thinking                       show the requested value, its source, the model's
 *                                 capability, the effective request and any warnings
 * /thinking &lt;value&gt;               set this task (portable value, see /thinking --help)
 * /thinking --session &lt;value&gt;     set the session default
 * /thinking --reset               clear this task's override
 * /thinking --policy=strict       store the resolution policy for this task
 * </pre>
 */
public class NaruThinkingDirective extends NaruDirectiveBase {

    public NaruThinkingDirective() {
        super("thinking", "ai", "control model thinking/reasoning");
        register(new AbstractSubCommand("", NText.ofPlain("show or set the thinking setting"),
                new SubCommandHelp("[<value>] [--session <value>] [--reset] [--policy=lenient|strict] [--session --policy=…] [--global --policy=…]",
                        "value: default, off, auto, minimal, low, medium, high, max, "
                                + "budget:<tokens>, native:<value>, native:effort=<value> or native:mode=<value>.\n"
                                + "Without a value, shows the requested setting, its source, the model capability, "
                                + "the effective request, exactness and any warnings.")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                NaruTask task = context.task();
                String sessionValue = null;
                boolean sessionSeen = false;
                boolean globalSeen = false;
                boolean reset = false;
                String policy = null;
                String value = null;
                while (cmdLine.hasNext()) {
                    NArg a = cmdLine.next().get();
                    if (a.isOption()) {
                        String key = a.key();
                        if ("--session".equals(key) || "-s".equals(key)) {
                            sessionSeen = true;
                            sessionValue = a.getStringValue().orElse(null);
                            if (sessionValue == null && cmdLine.hasNext()
                                    && !cmdLine.peek().get().isOption()) {
                                sessionValue = cmdLine.next().get().image();
                            }
                        } else if ("--global".equals(key)) {
                            globalSeen = true;
                        } else if ("--reset".equals(key)) {
                            reset = Boolean.TRUE.equals(a.booleanValue());
                        } else if ("--policy".equals(key)) {
                            policy = a.getStringValue().orElse(null);
                            if (policy == null && cmdLine.hasNext() && !cmdLine.peek().get().isOption()) {
                                policy = cmdLine.next().get().image();
                            }
                            if (!"lenient".equalsIgnoreCase(policy) && !"strict".equalsIgnoreCase(policy)) {
                                return fail(context, "invalid policy '%s' (expected lenient or strict)", policy);
                            }
                        } else {
                            return fail(context, "unknown option '%s'", key);
                        }
                    } else if (value == null) {
                        value = a.image();
                    } else {
                        return fail(context, "unexpected argument '%s'", a.image());
                    }
                }
                if (globalSeen && policy == null) {
                    return fail(context, "--global needs --policy=lenient|strict");
                }
                if (policy != null) {
                    NaruThinkingPolicy pp = "strict".equalsIgnoreCase(policy)
                            ? NaruThinkingPolicy.STRICT : NaruThinkingPolicy.LENIENT;
                    if (globalSeen) {
                        if (task.session() == null || task.session().agent() == null) {
                            return fail(context, "no workspace is open for a global policy");
                        }
                        NaruThinkingPolicy.setGlobal(task.session().agent(), pp);
                        context.outln(NMsg.ofC("Global thinking policy set to '%s'.", pp.wireName()));
                        return NaruStmtResult.ofSuccess(NElement.of(pp.wireName()));
                    }
                    if (sessionSeen && sessionValue == null) {
                        if (task.session() == null) {
                            return fail(context, "no session is open for a session policy");
                        }
                        NaruThinkingPolicy.setSession(task.session(), pp);
                        context.outln(NMsg.ofC("Session thinking policy set to '%s'.", pp.wireName()));
                        return NaruStmtResult.ofSuccess(NElement.of(pp.wireName()));
                    }
                    NaruThinkingPolicy.set(task, pp);
                }
                NaruThinkingCapability capability = NaruThinkingSupport.capability(task);
                if (sessionSeen) {
                    if (sessionValue == null) {
                        return fail(context, "--session needs a value");
                    }
                    NaruThinkingSetting setting;
                    try {
                        setting = NaruThinkingSetting.parse(sessionValue);
                    } catch (RuntimeException e) {
                        return fail(context, "%s (allowed for this model: %s)",
                                e.getMessage(), NaruThinkingResolver.allowedValues(capability));
                    }
                    sessionValue = setting.format();
                    NaruThinkingResolution r = task.session().thinking(setting);
                    if (r.hasError()) {
                        return fail(context, "%s", r.error());
                    }
                    context.outln(NMsg.ofC("Session thinking default set to '%s'.", sessionValue));
                    printWarnings(context, r);
                    return NaruStmtResult.ofSuccess(NElement.of(sessionValue));
                }
                if (reset) {
                    NaruThinkingResolution r = task.thinking(NaruThinkingSetting.DEFAULT);
                    context.outln(NMsg.ofC("Task thinking override cleared; effective: %s", r.request().format()));
                    printWarnings(context, r);
                    return NaruStmtResult.ofSuccess(NElement.of("default"));
                }
                if (value == null) {
                    return show(context, task);
                }
                NaruThinkingSetting setting;
                try {
                    setting = NaruThinkingSetting.parse(value);
                } catch (RuntimeException e) {
                    return fail(context, "%s (allowed for this model: %s)",
                            e.getMessage(), NaruThinkingResolver.allowedValues(capability));
                }
                NaruThinkingResolution r = task.thinking(setting);
                if (r.hasError()) {
                    return fail(context, "%s", r.error());
                }
                context.outln(NMsg.ofC("Thinking set to '%s'; effective request: %s",
                        r.setting().format(), r.request().format()));
                printWarnings(context, r);
                return NaruStmtResult.ofSuccess(NElement.of(r.request().format()));
            }
        });
    }

    private NaruStmtResult show(SubCommandContext context, NaruTask task) {
        NaruThinkingCapability capability = NaruThinkingSupport.capability(task);
        NaruThinkingSupport.Lookup lookup = NaruThinkingSupport.lookup(task.session(), task.model(), false);
        NaruThinkingSetting requested = NaruThinkingSupport.setting(task);
        NaruThinkingResolution r = NaruThinkingSupport.resolution(task);
        context.outln(NMsg.ofC("thinking: %s", requested.format()));
        context.outln(NMsg.ofC("  source     : %s", NaruThinkingSupport.source(task)));
        context.outln(NMsg.ofC("  capability : %s (%s)",
                NaruThinkingResolver.describe(capability), NaruThinkingSupport.describeSource(lookup)));
        context.outln(NMsg.ofC("  effective  : %s", r.request().format()));
        if (requested.isRank()
                && r.request().depthType() == net.thevpc.naru.api.model.NaruThinkingRequest.DepthType.BUDGET) {
            context.outln(NMsg.ofC("  budget     : %s tokens (rank %s via model.thinking.levelBudgets)",
                    r.request().budget(), requested.rank().wireName()));
        }
        context.outln(NMsg.ofC("  exactness  : thinking=%s, depth=%s",
                r.request().thinkingExactness().name().toLowerCase(),
                r.request().depthExactness().name().toLowerCase()));
        context.outln(NMsg.ofC("  policy     : %s (%s)",
                NaruThinkingPolicy.from(task).wireName(), NaruThinkingPolicy.source(task)));
        context.outln(NMsg.ofC("  allowed    : %s", NaruThinkingResolver.allowedValues(capability)));
        String stale = NaruThinkingSupport.presetStaleWarning(task);
        if (stale != null) {
            context.outln(NMsg.ofC("  warning: %s", stale).asWarning());
        }
        for (NaruThinkingPresets.Problem problem : NaruThinkingPresets.problems()) {
            context.outln(NMsg.ofC("  warning: preset file %s", problem.describe()).asWarning());
        }
        printWarnings(context, r);
        return NaruStmtResult.ofSuccess(r.toElement());
    }

    private static void printWarnings(SubCommandContext context, NaruThinkingResolution resolution) {
        if (resolution.hasError()) {
            context.outln(NMsg.ofC("  error: %s", resolution.error()).asError());
        }
        for (String warning : resolution.warnings()) {
            context.outln(NMsg.ofC("  warning: %s", warning).asWarning());
        }
    }

    private static NaruStmtResult fail(SubCommandContext context, String format, Object... args) {
        context.errln(NMsg.ofC("Error: " + format, args).asError());
        return NaruStmtResult.ofError();
    }

    @Override
    public NArgCompleteResult resolveCandidates(NCmdLine cmdLine, NArgCompletePosition pos, NaruSession session) {
        int wordIndex = pos.wordIndex();
        String[] words = cmdLine.toStringArray();
        String prefix = wordIndex < words.length ? words[wordIndex] : "";
        List<NArgCompleteCandidate> out = new ArrayList<>();
        if (prefix.startsWith("-")) {
            for (String option : new String[]{"--session", "--reset", "--global",
                    "--policy=lenient", "--policy=strict"}) {
                if (option.startsWith(prefix)) {
                    out.add(NArgCompleteCandidate.of(option));
                }
            }
            return NArgCompleteResult.ofCandidates(out);
        }
        NaruTask task = session == null ? null : session.tasks().stream()
                .filter(NaruTask::isConversation).findFirst().orElse(null);
        NaruThinkingCapability capability = task == null
                ? NaruThinkingCapability.none() : NaruThinkingSupport.capability(task);
        List<String> values = new ArrayList<>(List.of(
                "default", "off", "auto", "minimal", "low", "medium", "high", "max", "budget:"));
        for (String v : capability.modes()) {
            values.add("native:mode=" + v);
        }
        for (String v : capability.levels()) {
            values.add("native:" + v);
        }
        for (String value : values) {
            if (value.startsWith(prefix)) {
                out.add(NArgCompleteCandidate.of(value, value));
            }
        }
        return NArgCompleteResult.ofCandidates(out);
    }
}
