package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.api.task.NaruRunTrace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class NaruRunTraceTest {
    @BeforeAll
    static void require() { Nuts.require(); }

    @Test
    public void snapshotBuildsParentChildTreeWithCountsAndStatus() {
        NPath dir = NPath.ofTempFolder("naru-run-trace-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(dir);
        NaruSession session = ws.newSession()
                .sessionDir(dir)
                .interaction(null)
                .configureDefaults(false)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
        NaruTask parent = session.newTask(NaruTaskSpec.of().name("parent"));
        NaruTask child = session.newTask(NaruTaskSpec.of().name("child").parentId(parent.id()));
        parent.addHistory(NaruMessage.user("hello"));
        parent.addHistory(NaruMessage.assistantWithToolCalls("", List.of(new NaruToolCall("c1", "t", Map.of()))));

        NaruRunTrace trace = NaruRunTrace.snapshot(session);
        assertEquals(1, trace.roots().size());
        NaruRunTrace.Node p = trace.roots().get(0);
        assertEquals(parent.id(), p.taskId());
        assertEquals(1, p.children().size());
        assertEquals(child.id(), p.children().get(0).taskId());
        assertTrue(p.historyMessages() >= 2, "history messages: " + p.historyMessages());
        assertEquals(1, p.toolCalls());
        assertTrue(p.held());
        String text = trace.formatPlain();
        assertTrue(text.contains("#" + parent.id()) && text.contains("parent"), text);
        assertTrue(text.contains("tools=1"), text);
        assertTrue(text.contains("#" + child.id()) && text.contains("  #"), text);
        NaruRunTrace.Node found = trace.find(child.id());
        assertNotNull(found);
        assertTrue(trace.formatPlain(found).startsWith("#" + child.id()));
        assertNotNull(trace.toElement());
    }
}
