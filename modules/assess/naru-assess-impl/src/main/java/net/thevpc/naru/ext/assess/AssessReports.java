package net.thevpc.naru.ext.assess;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Plain-text rendering of runs; shared by the console and the desktop app. */
public final class AssessReports {
    private AssessReports() {
    }

    public static String duration(long ms) {
        long s = ms / 1000;
        return s >= 60 ? (s / 60) + "m" + String.format("%02d", s % 60) + "s" : s + "s";
    }

    public static String tokens(long n) {
        return n >= 10_000 ? String.format(Locale.ROOT, "%.1fk", n / 1000.0) : String.valueOf(n);
    }

    public static String scoreText(double score, int max) {
        return String.format(Locale.ROOT, "%.0f/%d", score, max);
    }

    public static List<String> taskLine(AssessTaskResult r) {
        List<String> out = new ArrayList<>();
        out.add(String.format(Locale.ROOT, "%-24s %-8s %-9s %7s  %7s  in %-7s out %-7s calls %-3d tools %-3d (err %d)",
                r.taskId, r.tier, r.status.name().toLowerCase(Locale.ROOT), scoreText(r.score(), r.maxScore()),
                duration(r.wallMillis), tokens(r.promptTokens), tokens(r.completionTokens), r.modelCalls, r.toolCalls, r.toolErrors));
        return out;
    }

    /** Header, one line per task, totals; with {@code detail} the failed checks under each task. */
    public static List<String> run(AssessRun run, boolean detail) {
        List<String> out = new ArrayList<>();
        out.add("run " + run.id + "  model " + run.model + "  asset " + run.assetId
                + (run.options == null || run.options.isBlank() ? "" : "  [" + run.options + "]"));
        for (AssessTaskResult r : run.results) {
            out.addAll(taskLine(r));
            if (detail) {
                if (r.error != null && !r.error.isBlank()) {
                    out.add("    error: " + oneLine(r.error));
                }
                for (AssessTaskResult.CheckResult c : r.checks) {
                    out.add(String.format(Locale.ROOT, "    %-4s %-14s %4.0f/%-3d %s", c.earned() >= 1.0 ? "ok" : "FAIL", c.id(),
                            c.earned() * c.points(), c.points(), c.earned() >= 1.0 ? "" : oneLine(c.detail())));
                }
                if (!r.toolsByName.isEmpty()) {
                    out.add("    tools: " + r.toolsByName.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                            .collect(Collectors.joining(", ")));
                }
                if (r.finalAnswer != null && !r.finalAnswer.isBlank()) {
                    out.add("    answer: " + truncate(oneLine(r.finalAnswer), 200));
                }
            }
        }
        out.add(String.format(Locale.ROOT, "TOTAL %s (%d/%d tasks perfect)  time %s  tokens in %s out %s",
                scoreText(run.score(), run.maxScore()), run.perfectCount(), run.results.size(), duration(run.wallMillis()),
                tokens(run.promptTokens()), tokens(run.completionTokens())));
        return out;
    }

    /**
     * Side-by-side table of several runs, plus the best model per tier. This is what
     * {@code /assess sweep} prints: the point of a sweep is not the individual runs but
     * which model to route each kind of task to on this machine.
     */
    public static List<String> comparison(List<AssessRun> runs) {
        List<String> out = new ArrayList<>();
        if (runs == null || runs.isEmpty()) {
            out.add("no runs to compare");
            return out;
        }
        Set<String> taskIdSet = new LinkedHashSet<>();
        int modelWidth = "model".length();
        for (AssessRun r : runs) {
            modelWidth = Math.max(modelWidth, r.model == null ? 0 : r.model.length());
            for (AssessTaskResult t : r.results) {
                taskIdSet.add(t.taskId);
            }
        }
        List<String> taskIds = new ArrayList<>(taskIdSet);
        out.add(String.format(Locale.ROOT, "sweep: %d model(s), %d task(s), asset %s",
                runs.size(), taskIds.size(), runs.get(0).assetId));
        StringBuilder legend = new StringBuilder("tasks: ");
        for (int i = 0; i < taskIds.size(); i++) {
            if (i > 0) {
                legend.append(", ");
            }
            legend.append(i + 1).append(' ').append(taskIds.get(i));
        }
        out.add(legend.toString());
        out.add(String.format(Locale.ROOT, "%-" + modelWidth + "s  %-10s  %-7s  %-7s  %-15s  per-task",
                "model", "score", "perfect", "time", "tokens in/out"));
        for (AssessRun r : runs) {
            Map<String, AssessTaskResult> byTask = new LinkedHashMap<>();
            for (AssessTaskResult t : r.results) {
                byTask.put(t.taskId, t);
            }
            double score = 0;
            int max = 0;
            StringBuilder cells = new StringBuilder();
            for (String id : taskIds) {
                AssessTaskResult t = byTask.get(id);
                if (cells.length() > 0) {
                    cells.append(' ');
                }
                if (t == null) {
                    cells.append('-');
                } else {
                    score += t.score();
                    max += t.maxScore();
                    cells.append(String.format(Locale.ROOT, "%.0f", t.score()));
                }
            }
            out.add(String.format(Locale.ROOT, "%-" + modelWidth + "s  %-10s  %-7s  %-7s  %-15s  %s",
                    r.model, scoreText(score, max), r.perfectCount() + "/" + r.results.size(),
                    duration(r.wallMillis()), tokens(r.promptTokens()) + "/" + tokens(r.completionTokens()),
                    cells));
        }
        out.add("");
        out.add("best by tier (score share, then wall time):");
        Set<String> tiersSeen = new LinkedHashSet<>();
        for (AssessRun r : runs) {
            for (AssessTaskResult t : r.results) {
                tiersSeen.add(t.tier);
            }
        }
        for (AssessTier tier : AssessTier.values()) {
            if (!tiersSeen.contains(tier.label())) {
                continue;
            }
            Best best = bestInTier(runs, tier.label());
            if (best != null) {
                out.add(String.format(Locale.ROOT, "  %-8s %-"+modelWidth+"s  %-10s  %d task(s) in %s",
                        tier.label(), best.run.model, scoreText(best.score, best.max), best.tasks,
                        duration(best.wallMillis)));
            }
        }
        Best overall = bestOverall(runs);
        if (overall != null) {
            out.add(String.format(Locale.ROOT, "  %-8s %-"+modelWidth+"s  %-10s  %d task(s) in %s",
                    "overall", overall.run.model, scoreText(overall.score, overall.max), overall.tasks,
                    duration(overall.wallMillis)));
        }
        return out;
    }

    private static final class Best {
        final AssessRun run;
        final double score;
        final int max;
        final long wallMillis;
        final int tasks;

        Best(AssessRun run, double score, int max, long wallMillis, int tasks) {
            this.run = run;
            this.score = score;
            this.max = max;
            this.wallMillis = wallMillis;
            this.tasks = tasks;
        }

        double share() {
            return max == 0 ? 0 : score / max;
        }
    }

    private static Best bestInTier(List<AssessRun> runs, String tier) {
        Best best = null;
        for (AssessRun r : runs) {
            double score = 0;
            int max = 0;
            long wall = 0;
            int n = 0;
            for (AssessTaskResult t : r.results) {
                if (!tier.equals(t.tier)) {
                    continue;
                }
                score += t.score();
                max += t.maxScore();
                wall += t.wallMillis;
                n++;
            }
            if (n == 0) {
                continue;
            }
            Best candidate = new Best(r, score, max, wall, n);
            if (better(candidate, best)) {
                best = candidate;
            }
        }
        return best;
    }

    private static Best bestOverall(List<AssessRun> runs) {
        Best best = null;
        for (AssessRun r : runs) {
            double score = 0;
            int max = 0;
            for (AssessTaskResult t : r.results) {
                score += t.score();
                max += t.maxScore();
            }
            if (r.results.isEmpty()) {
                continue;
            }
            Best candidate = new Best(r, score, max, r.wallMillis(), r.results.size());
            if (better(candidate, best)) {
                best = candidate;
            }
        }
        return best;
    }

    /** Higher score share wins; equal share prefers the shorter run. */
    private static boolean better(Best candidate, Best current) {
        if (current == null) {
            return true;
        }
        int byShare = Double.compare(candidate.share(), current.share());
        return byShare != 0 ? byShare > 0 : candidate.wallMillis < current.wallMillis;
    }

    public static List<String> runs(List<AssessRun> runs) {
        List<String> out = new ArrayList<>();
        if (runs.isEmpty()) {
            out.add("no assessment runs yet (try: /assess run <model>)");
        }
        for (AssessRun r : runs) {
            out.add(String.format(Locale.ROOT, "%-18s %-32s %-9s %8s  %s  in %s out %s", r.id, r.model, r.assetId,
                    scoreText(r.score(), r.maxScore()), duration(r.wallMillis()), tokens(r.promptTokens()),
                    tokens(r.completionTokens())));
        }
        return out;
    }

    public static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    public static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
