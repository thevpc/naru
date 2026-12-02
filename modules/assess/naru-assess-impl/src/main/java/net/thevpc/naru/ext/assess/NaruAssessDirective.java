package net.thevpc.naru.ext.assess;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.nuts.cmdline.NArg;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;

/**
 * {@code /assess} — measures how well a model does real work. A run performs the tasks of an
 * asset (a reference project plus prompts) with the chosen model in isolated naru sessions,
 * scores each outcome with deterministic checks, and reports score, time, tokens and tool use.
 */
public class NaruAssessDirective extends NaruDirectiveBase {

    public NaruAssessDirective() {
        super("assess", "ai", "assess a model against reference coding tasks");
        noCommand("list");
        register(new AbstractSubCommand("list", NText.ofPlain("list assets and their tasks"),
                new SubCommandHelp("[--asset=<id>]", "show one asset; default all")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeList(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("run", NText.ofPlain("run a model against an asset"),
                new SubCommandHelp("<provider/model> [--asset=<id>]", "model as registered, e.g. ollama/qwen3-coder:30b; default asset java-ref"),
                new SubCommandHelp("[--tier=simple|normal|complex|expert] [--task=<id>[,<id>...]]", "narrow the tasks; default all"),
                new SubCommandHelp("[--timeout-scale=<x>]", "multiply every wall-clock cap (tiers: 5/10/20/30 min); slow local models need more"),
                new SubCommandHelp("[--thinking=on|off] [--max-steps=<n>] [--keep]", "force reasoning on/off, bound tool rounds per turn, keep work dirs")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeRun(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("sweep", NText.ofPlain("assess several models and compare them"),
                new SubCommandHelp("<provider/model>[,<provider/model>...] [--asset=<id>]", "run the same tasks against each listed model, then print a comparison and the best model per tier"),
                new SubCommandHelp("[--tier=simple|normal|complex|expert] [--task=<id>[,<id>...]]", "narrow the tasks; default all"),
                new SubCommandHelp("[--timeout-scale=<x>]", "multiply every wall-clock cap (tiers: 5/10/20/30 min); slow local models need more"),
                new SubCommandHelp("[--thinking=on|off] [--max-steps=<n>] [--keep]", "force reasoning on/off, bound tool rounds per turn, keep work dirs")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeSweep(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("report", NText.ofPlain("show a finished run"),
                new SubCommandHelp("[<runId>|last] [--detail] [--log]", "scores per task; --detail adds failed checks, tools and the answer; --log the session transcript")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeReport(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("runs", NText.ofPlain("list past runs, newest first")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                AssessReports.runs(new AssessStore().list()).forEach(l -> print(context, l));
                return NaruStmtResult.ofSuccess();
            }
        });
    }

    // ── /assess list ───────────────────────────────────────────────────────────

    private NaruStmtResult executeList(SubCommandContext context, NCmdLine cmdLine) {
        String only = null;
        while (cmdLine.hasNext()) {
            String a = cmdLine.next().get().image();
            if (a.startsWith("--asset=")) {
                only = a.substring("--asset=".length());
            } else {
                return fail(context, "unexpected argument '" + a + "'");
            }
        }
        for (AssessAsset asset : AssessAssets.all()) {
            if (only != null && !only.equals(asset.id())) {
                continue;
            }
            print(context, asset.id() + " — " + asset.description());
            for (AssessTask t : asset.tasks()) {
                print(context, String.format(Locale.ROOT, "  %-24s %-8s %3d pts  cap %2dm  %s", t.id(), t.tier().label(),
                        t.totalPoints(), t.tier().defaultMinutes(), t.title()));
            }
        }
        return NaruStmtResult.ofSuccess();
    }

    // ── /assess run ────────────────────────────────────────────────────────────

    /** One parsed {@code run}/{@code sweep} command line. */
    private static final class Selection {
        final List<String> models = new ArrayList<>();
        String assetId = "java-ref";
        AssessTier tier;
        final List<String> taskIds = new ArrayList<>();
        final AssessOptions options = new AssessOptions();
    }

    /** An asset plus the tasks narrowed down from the command line. */
    private static final class Plan {
        AssessAsset asset;
        List<AssessTask> tasks;
    }

    /**
     * Parses the options shared by {@code run} and {@code sweep}. Non-option words are
     * models; a comma-separated word is several models, so both
     * {@code sweep a b} and {@code sweep a,b} work.
     */
    private NaruStmtResult parseSelection(SubCommandContext context, NCmdLine cmdLine, Selection sel) {
        try {
            while (cmdLine.hasNext()) {
                NArg arg = cmdLine.next().get();
                String a = arg.image();
                if (!a.startsWith("--")) {
                    for (String model : a.split(",")) {
                        if (!model.isBlank()) {
                            sel.models.add(model.trim());
                        }
                    }
                } else if (a.startsWith("--asset=")) {
                    sel.assetId = value(a);
                } else if (a.startsWith("--tier=")) {
                    sel.tier = AssessTier.parse(value(a));
                } else if (a.startsWith("--task=")) {
                    for (String id : value(a).split(",")) {
                        sel.taskIds.add(id.trim());
                    }
                } else if (a.startsWith("--timeout-scale=")) {
                    sel.options.timeoutScale = Double.parseDouble(value(a));
                } else if (a.startsWith("--thinking=")) {
                    String v = value(a);
                    if (!v.equals("on") && !v.equals("off")) {
                        return fail(context, "--thinking expects on|off");
                    }
                    sel.options.thinking = v.equals("on");
                } else if (a.startsWith("--max-steps=")) {
                    sel.options.maxSteps = Integer.parseInt(value(a));
                } else if (a.equals("--keep")) {
                    sel.options.keepWorkDir = true;
                } else {
                    return fail(context, "unknown option '" + a + "'");
                }
            }
        } catch (IllegalArgumentException e) {
            return fail(context, e.getMessage());
        }
        return null;
    }

    /** Resolves the asset and narrows its tasks; prints the reason and returns null on error. */
    private Plan plan(SubCommandContext context, Selection sel) {
        Optional<AssessAsset> asset = AssessAssets.find(sel.assetId);
        if (asset.isEmpty()) {
            fail(context, "unknown asset '" + sel.assetId + "' (see /assess list)");
            return null;
        }
        List<AssessTask> tasks = new ArrayList<>();
        for (AssessTask t : asset.get().tasks()) {
            if ((sel.tier == null || t.tier() == sel.tier)
                    && (sel.taskIds.isEmpty() || sel.taskIds.contains(t.id()))) {
                tasks.add(t);
            }
        }
        for (String id : sel.taskIds) {
            if (tasks.stream().noneMatch(t -> t.id().equals(id))) {
                fail(context, "no task '" + id + "' selected (see /assess list)");
                return null;
            }
        }
        if (tasks.isEmpty()) {
            fail(context, "no task matches the selection");
            return null;
        }
        Plan p = new Plan();
        p.asset = asset.get();
        p.tasks = tasks;
        return p;
    }

    private NaruStmtResult executeRun(SubCommandContext context, NCmdLine cmdLine) {
        Selection sel = new Selection();
        NaruStmtResult err = parseSelection(context, cmdLine, sel);
        if (err != null) {
            return err;
        }
        if (sel.models.isEmpty()) {
            return fail(context, "usage: /assess run <provider/model> [options] (see /assess help)");
        }
        if (sel.models.size() > 1) {
            return fail(context, "one model per run; use /assess sweep to compare several models");
        }
        String model = sel.models.get(0);
        Plan plan = plan(context, sel);
        if (plan == null) {
            return NaruStmtResult.ofError();
        }
        print(context, "assessing " + model + " on " + plan.asset.id() + ": " + plan.tasks.size() + " task(s)");
        AssessStore store = new AssessStore();
        AssessRun run = AssessRunner.run(plan.asset, plan.tasks, model, sel.options, store, line -> print(context, line));
        print(context, "");
        AssessReports.run(run, true).forEach(l -> print(context, l));
        print(context, "saved " + store.runsDir().resolve(run.id + ".json"));
        return NaruStmtResult.ofSuccess();
    }

    private NaruStmtResult executeSweep(SubCommandContext context, NCmdLine cmdLine) {
        Selection sel = new Selection();
        NaruStmtResult err = parseSelection(context, cmdLine, sel);
        if (err != null) {
            return err;
        }
        if (sel.models.isEmpty()) {
            return fail(context, "usage: /assess sweep <provider/model>[,<provider/model>...] [options] (see /assess help)");
        }
        List<String> models = new ArrayList<>(new LinkedHashSet<>(sel.models));
        Plan plan = plan(context, sel);
        if (plan == null) {
            return NaruStmtResult.ofError();
        }
        print(context, "sweeping " + models.size() + " model(s) on " + plan.asset.id()
                + ": " + plan.tasks.size() + " task(s) each");
        AssessStore store = new AssessStore();
        List<AssessRun> runs = new ArrayList<>();
        for (int i = 0; i < models.size(); i++) {
            String model = models.get(i);
            print(context, "");
            print(context, "▶▶ [" + (i + 1) + "/" + models.size() + "] " + model);
            AssessRun run = AssessRunner.run(plan.asset, plan.tasks, model, sel.options, store,
                    line -> print(context, line));
            runs.add(run);
            print(context, "");
            AssessReports.run(run, false).forEach(l -> print(context, l));
            print(context, "saved " + store.runsDir().resolve(run.id + ".json"));
        }
        print(context, "");
        AssessReports.comparison(runs).forEach(l -> print(context, l));
        return NaruStmtResult.ofSuccess();
    }

    // ── /assess report ─────────────────────────────────────────────────────────

    private NaruStmtResult executeReport(SubCommandContext context, NCmdLine cmdLine) {
        String id = "last";
        boolean detail = false;
        boolean log = false;
        while (cmdLine.hasNext()) {
            String a = cmdLine.next().get().image();
            if (a.equals("--detail")) {
                detail = true;
            } else if (a.equals("--log")) {
                log = true;
            } else if (a.startsWith("--")) {
                return fail(context, "unknown option '" + a + "'");
            } else {
                id = a;
            }
        }
        Optional<AssessRun> run = new AssessStore().find(id);
        if (run.isEmpty()) {
            return fail(context, "no such run '" + id + "' (see /assess runs)");
        }
        AssessReports.run(run.get(), detail).forEach(l -> print(context, l));
        if (log) {
            for (AssessTaskResult r : run.get().results) {
                print(context, "---- transcript " + r.taskId);
                r.transcript.lines().forEach(l -> print(context, l));
            }
        }
        return NaruStmtResult.ofSuccess();
    }

    private static String value(String optionImage) {
        return optionImage.substring(optionImage.indexOf('=') + 1);
    }

    private static void print(SubCommandContext context, String line) {
        context.outln(NMsg.ofC("%s", NText.ofPlain(line)));
    }

    private static NaruStmtResult fail(SubCommandContext context, String message) {
        context.errln(NMsg.ofC("%s", NText.ofPlain("Error: " + message)));
        return NaruStmtResult.ofError();
    }
}
