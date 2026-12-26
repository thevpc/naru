package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.scheduler.NaruEventLogListener;
import net.thevpc.naru.impl.engine.NaruSessionImpl;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruEventLogListenerTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruSessionImpl session() {
        NPath dir = NPath.ofTempFolder("naru-event-log-" + System.nanoTime());
        NaruWorkspace workspace = NaruWorkspace.of();
        workspace.projectDirectory(dir);
        return (NaruSessionImpl) workspace.newSession()
                .sessionDir(dir)
                .interaction(null)
                .configureDefaults(false)
                .build();
    }

    @Test
    void listenersReceiveAppendsAndRemovedListenersDoNot() {
        NaruSessionImpl s = session();
        List<String> names = new ArrayList<>();
        NaruEventLogListener listener = e -> names.add(e.name());
        s.eventLog().addListener(listener);

        s.fireEvent("custom-one", Map.of("k", NElement.of("v")));
        s.fireEvent("custom-two", Map.of());

        assertEquals(List.of("custom-one", "custom-two"), names);
        assertEquals(2, s.eventLog().currentSeq());

        s.eventLog().removeListener(listener);
        s.fireEvent("custom-three", Map.of());
        assertEquals(List.of("custom-one", "custom-two"), names);
    }

    @Test
    void replayAfterCursorReturnsOnlyNewerEventsAndDetectsGaps() {
        NaruSessionImpl s = session();
        s.fireEvent("e1", Map.of());
        s.fireEvent("e2", Map.of());
        s.fireEvent("e3", Map.of());

        long target = 2L;
        assertEquals(List.of("e3"), s.eventLog().replayAfter(target).stream().map(NaruEvent::name).toList());
        assertFalse(s.eventLog().hasGapAfter(target));

        s.eventLog().drop(1);
        assertTrue(s.eventLog().hasGapAfter(0), "dropping before the cursor is a gap for a replay from 0");
        assertFalse(s.eventLog().hasGapAfter(1), "the cursor already moved past the dropped event");
        assertTrue(s.eventLog().replayAfter(0).stream().map(NaruEvent::name).toList().containsAll(List.of("e2", "e3")));

        s.eventLog().drop(2);
        s.eventLog().drop(3);
        assertTrue(s.eventLog().hasGapAfter(2), "an empty retained log after the cursor is a gap");
        assertFalse(s.eventLog().hasGapAfter(3), "nothing newer than cursor 3 exists");
        s.fireEvent("e4", Map.of());
        s.eventLog().drop(4);
        assertTrue(s.eventLog().hasGapAfter(3), "event 4 existed and was dropped, so cursor 3 has a gap");

        NaruSessionImpl hole = session();
        hole.fireEvent("h1", Map.of());
        hole.fireEvent("h2", Map.of());
        hole.fireEvent("h3", Map.of());
        hole.eventLog().drop(2);
        assertTrue(hole.eventLog().hasGapAfter(1),
                "a hole after the cursor is a gap even while older events remain retained");
        assertTrue(hole.eventLog().hasGapAfter(0), "the hole is also visible from the start of the log");
        assertFalse(hole.eventLog().hasGapAfter(2), "cursor 2 is already past the dropped event 2");
        assertEquals(List.of("h3"),
                hole.eventLog().replayAfter(1).stream().map(NaruEvent::name).toList());
    }
}
