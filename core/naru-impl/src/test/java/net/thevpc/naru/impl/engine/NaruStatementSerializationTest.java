package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.naru.impl.engine.stmt.NaruCallStmt;
import net.thevpc.naru.impl.engine.stmt.NaruPromptStmt;
import net.thevpc.naru.impl.engine.stmt.NaruSetStmt;
import net.thevpc.naru.impl.engine.stmt.shared.NaruStatementHelper;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Saved/routine statements must survive the same name-based round trip used by task frames. */
class NaruStatementSerializationTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void promptSetAndCallStatementsRoundTripThroughTheirSerializedNames() {
        NaruPromptStmt prompt = new NaruPromptStmt("inspect this").images(List.of("AAAA"));
        NaruStatement promptBack = NaruStatementHelper.of(prompt.toElement());
        NaruPromptStmt p = assertInstanceOf(NaruPromptStmt.class, promptBack);
        assertEquals("inspect this", p.prompt());
        assertEquals(List.of("AAAA"), p.images());

        NaruSetStmt set = new NaruSetStmt("answer", "1 + 2");
        NaruStatement setBack = NaruStatementHelper.of(set.toElement());
        assertInstanceOf(NaruSetStmt.class, setBack);
        NElement setPayload = setBack.toElement().asObject().get().get("expression").orNull();
        assertNotNull(setPayload);
        assertEquals("1 + 2", setPayload.asStringValue().orElse(""));

        NaruCallStmt call = new NaruCallStmt("my-routine");
        NaruStatement callBack = NaruStatementHelper.of(call.toElement());
        assertInstanceOf(NaruCallStmt.class, callBack);
        NElement callPayload = callBack.toElement().asObject().get().get("cmd").orNull();
        assertNotNull(callPayload);
        assertEquals("my-routine", callPayload.asStringValue().orElse(""));
    }
}
