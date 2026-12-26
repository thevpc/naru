package net.thevpc.naru.impl.engine.stmt;

import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NListContainerElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NBlankable;

/**
 * Asks the human for one line of input and optionally stores the answer in a task variable.
 *
 * <p>Syntax: {@code /input [--var=<name>] <prompt...>}. The statement parks the task on
 * the session's normal input channel (the same one an interactive readline uses) and
 * resumes when the answer is delivered, so a background task can ask a question without
 * being foreground. The raw answer is also published as the statement result.
 */
public class NaruInputStmt extends NaruStatement implements Cloneable {

    private String varName;
    private String prompt;
    private boolean runtimeWaiting;

    public NaruInputStmt(String args) {
        super(Type.INPUT);
        parseArgs(args);
    }

    public NaruInputStmt(NElement element) {
        super(Type.INPUT, element);
        NListContainerElement lc = element.asListContainer().orNull();
        if (lc != null) {
            this.varName = lc.getStringValue("var").orNull();
            this.prompt = lc.getStringValue("prompt").orNull();
            this.runtimeWaiting = lc.getBooleanValue("runtimeWaiting").orElse(false);
        }
    }

    private void parseArgs(String args) {
        String s = args == null ? "" : args.trim();
        if (s.startsWith("--var=")) {
            int sp = firstWhitespace(s);
            if (sp < 0) {
                varName = s.substring("--var=".length()).trim();
                prompt = "";
            } else {
                varName = s.substring("--var=".length(), sp).trim();
                prompt = s.substring(sp + 1).trim();
            }
        } else if (s.startsWith("--var ")) {
            String rest = s.substring("--var ".length()).trim();
            int sp = firstWhitespace(rest);
            if (sp < 0) {
                varName = rest;
                prompt = "";
            } else {
                varName = rest.substring(0, sp).trim();
                prompt = rest.substring(sp + 1).trim();
            }
        } else {
            prompt = s;
        }
    }

    private static int firstWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    public String varName() {
        return varName;
    }

    public String prompt() {
        return prompt;
    }

    @Override
    public NObjectElementBuilder toElementBuilder() {
        NObjectElementBuilder a = super.toElementBuilder();
        if (!NBlankable.isBlank(varName)) {
            a.set("var", varName);
        }
        if (prompt != null) {
            a.set("prompt", prompt);
        }
        if (runtimeWaiting) {
            a.set("runtimeWaiting", true);
        }
        return a;
    }

    @Override
    public void exec(NaruTask task) {
        String restored = task.consumeInput();
        if (!runtimeWaiting) {
            if (restored == null) {
                NaruInputStmt waiting = (NaruInputStmt) copy();
                waiting.runtimeWaiting = true;
                task.prependStatement(waiting);
                task.requestInput(NMsg.ofC("%s", prompt == null ? "" : prompt));
                return;
            }
            apply(task, restored);
            return;
        }
        if (restored == null) {
            task.prependStatement(copy());
            task.requestInput(NMsg.ofC("%s", prompt == null ? "" : prompt));
            return;
        }
        apply(task, restored);
    }

    private void apply(NaruTask task, String answer) {
        String value = answer == null ? "" : answer;
        if (!NBlankable.isBlank(varName)) {
            task.setTaskEnv(varName, NElement.ofString(value));
        }
        if (task.frame() != null) {
            task.frame().lastResult(NaruStmtResult.ofSuccess(NElement.ofString(value)));
        }
        task.defaultAdvance(this);
    }
}
