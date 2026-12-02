package net.thevpc.naru.ext.assess;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The sweep view must make the per-tier winner obvious, not just repeat the totals. */
class AssessReportsTest {

    @Test
    void comparisonNamesAWinnerPerTierAndAnOverallWinner() {
        AssessRun a = run("ollama/a:1b",
                task("simple-fix-divide", "simple", 1.0, 1000),
                task("normal-balance-at", "normal", 0.5, 2000));
        AssessRun b = run("ollama/b:1b",
                task("simple-fix-divide", "simple", 0.5, 5000),
                task("normal-balance-at", "normal", 1.0, 3000));

        List<String> lines = AssessReports.comparison(List.of(a, b));
        String text = String.join("\n", lines);

        assertTrue(text.contains("sweep: 2 model(s), 2 task(s)"), text);
        assertTrue(text.contains("1 simple-fix-divide") && text.contains("2 normal-balance-at"), text);
        assertTrue(lines.stream().anyMatch(l -> l.matches("\\s+simple\\s+ollama/a:1b.*100/100.*")), text);
        assertTrue(lines.stream().anyMatch(l -> l.matches("\\s+normal\\s+ollama/b:1b.*100/100.*")), text);
        // both score 150/200 overall; the shorter run (a) wins the tie
        assertTrue(lines.stream().anyMatch(l -> l.matches("\\s+overall\\s+ollama/a:1b.*150/200.*")), text);
    }

    @Test
    void comparisonToleratesDifferentTaskSets() {
        AssessRun a = run("ollama/a:1b", task("simple-fix-divide", "simple", 1.0, 500));
        AssessRun b = run("ollama/b:1b", task("normal-balance-at", "normal", 1.0, 500));

        List<String> lines = AssessReports.comparison(List.of(a, b));
        String text = String.join("\n", lines);

        assertTrue(text.contains("1 simple-fix-divide") && text.contains("2 normal-balance-at"), text);
        // absent scores are drawn as '-', so a row has one number and one dash
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("ollama/a:1b") && l.contains(" -")), text);
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("ollama/b:1b") && l.contains("- 100")), text);
    }

    private static AssessRun run(String model, AssessTaskResult... tasks) {
        AssessRun r = new AssessRun();
        r.id = "test-" + model;
        r.model = model;
        r.assetId = "java-ref";
        for (AssessTaskResult t : tasks) {
            r.results.add(t);
        }
        return r;
    }

    private static AssessTaskResult task(String id, String tier, double fraction, long wallMillis) {
        AssessTaskResult t = new AssessTaskResult();
        t.taskId = id;
        t.tier = tier;
        t.status = AssessTaskResult.Status.COMPLETED;
        t.wallMillis = wallMillis;
        t.checks.add(new AssessTaskResult.CheckResult("hidden", "hidden", 100, fraction, "test"));
        return t;
    }
}
