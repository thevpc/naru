package net.thevpc.naru.api.scheduler;

import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.text.NMsg;

import java.util.List;

public interface NaruTaskSchedulerView {
    void status(NaruTaskStatus newStatus);
    void doing(NaruStatement doing);
    void deliverInput(String line);
    default void deliverInput(String line, List<String> images) { deliverInput(line); }

    NMsg pendingPrompt();
}
