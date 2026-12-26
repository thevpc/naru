package net.thevpc.naru.impl.engine.routine;

import net.thevpc.naru.api.agent.NaruVisibility;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class NaruRoutineMemTest {

    @Test
    public void appendLineWorksOnANewRoutine() {
        NaruRoutineMem routine = new NaruRoutineMem("id", "demo", NaruVisibility.PRIVATE);
        routine.appendLine("/print one");
        routine.appendLine("/print two");

        assertEquals(2, routine.getLinesSet().size());
        assertEquals("/print one", routine.getLinesSet().firstEntry().getValue());
        assertEquals("/print two", routine.getLinesSet().lastEntry().getValue());
    }
}
