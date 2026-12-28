package net.thevpc.naru.impl.engine.stmt;

import net.thevpc.naru.api.agent.NaruInputMode;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.text.NMsg;

import java.util.List;

public class NaruReadlineStmt extends NaruStatement implements Cloneable{

    public static final String DEFAULT_BLOCK_SEPARATOR = "≫";
    public static final String DEFAULT_LINE_SEPARATOR = "›";
    public static final String DEFAULT_PROMPT = "なる";
    private boolean runtimeWaiting = false; // false=first time, true=resumed
    public NaruReadlineStmt() {
        super(Type.READLINE);
    }

    public NaruReadlineStmt(NElement element) {
        super(Type.READLINE,element);
    }


    @Override
    public void exec(NaruTask task) {
        // Input from the prompt is the human owner's, even when the task runs as an
        // agent: stamping the readline and the statements it parses keeps policy
        // checks on what the user types speaking for the user.
        if (creatorActor == null && task.session() != null) {
            creatorActor(task.session().userActor());
        }

        if (!runtimeWaiting) {
            // A restored task comes back with the runtime flag lost, so this same statement
            // can run for a second time while its parked answer is already in the buffer.
            // Consuming it here is what keeps a message delivered around a restart from being
            // swallowed by a freshly-armed prompt that waits for a line nobody will retype.
            String restored = task.consumeInput();
            if (restored == null) {
                // Phase A — first time: block and wait for input
                NaruReadlineStmt selfCopy = (NaruReadlineStmt) copy();
                selfCopy.runtimeWaiting = true;

                // prepend self copy — will process input when resumed
                task.prependStatement(selfCopy);
                task.requestInput(NMsg.ofC("%s%s ", NMsg.ofStyledPrimary1(DEFAULT_PROMPT),
                    task.inputMode()== NaruInputMode.LINE ? NMsg.ofStyledSeparator(DEFAULT_LINE_SEPARATOR): NMsg.ofStyledString(DEFAULT_BLOCK_SEPARATOR)
                ));
                return;
            }
            applyLine(task, restored, task.consumeInputImages());
            return;
        }

        String line =task.consumeInput();
        List<String> images = task.consumeInputImages();

        if (line == null) {
            task.defaultAdvance(this);
            return;
        }

        applyLine(task, line, images);
    }

    @Override
    public NObjectElementBuilder toElementBuilder() {
        NObjectElementBuilder a = super.toElementBuilder();
        a.set("runtimeWaiting", runtimeWaiting);
        return a;
    }

    private net.thevpc.naru.api.access.NaruActor readlineActor(NaruTask task) {
        return task != null && task.session() != null ? task.session().userActor() : creatorActor;
    }

    private void applyLine(NaruTask task, String line, List<String> images) {
        List<String> attachedImages = images == null ? List.of() : images;
        switch (task.inputMode()) {
            case LINE: {
                String effectiveLine = line == null ? "" : line;
                if (effectiveLine.isBlank() && !attachedImages.isEmpty()) {
                    effectiveLine = "Please review the attached image(s).";
                }
                StringBuilder sb = new StringBuilder();
                sb.append(task.inputBuffer());
                if (sb.length() > 0) {
                    sb.append("\n");
                }
                sb.append(effectiveLine);
                task.inputBuffer("");
                NaruStatement stmt = task.parseStatement(sb.toString()).orNull();
                if (stmt instanceof NaruPromptStmt promptStmt && !attachedImages.isEmpty()) {
                    promptStmt.images(attachedImages);
                }
                if (stmt != null) {
                    task.addStatement(stmt.creatorActor(readlineActor(task)));
                }
                task.defaultAdvance(this);
                break;
            }
            case BLOC: {
                if(line.trim().equals("/buffer")) {
                    task.inputMode(task.inputMode() == NaruInputMode.LINE ? NaruInputMode.BLOC : NaruInputMode.LINE);
                }else if(line.trim().equals("/go")){
                    String b= task.inputBuffer();
                    task.inputBuffer("");
                    NaruStatement stmt = task.parseStatement(b).orNull();
                    if (stmt != null) {
                        task.addStatement(stmt.creatorActor(readlineActor(task)));
                    }
                }else {
                    StringBuilder sb = new StringBuilder();
                    sb.append(task.inputBuffer());
                    if (sb.length() > 0) {
                        sb.append("\n");
                    }
                    sb.append(line);
                    task.inputBuffer(sb.toString());
                }
                task.defaultAdvance(this);
                break;
            }
            default:{
                task.defaultAdvance(this);
            }
        }
    }
}
