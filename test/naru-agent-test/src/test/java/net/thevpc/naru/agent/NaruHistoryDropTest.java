package net.thevpc.naru.agent;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.api.registry.NaruDirectiveCallContext;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.ext.tools.llm.NaruHistoryDirective;
import net.thevpc.naru.impl.registry.NaruDirectiveCallContextImpl;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /history delete} must not leave a tool call without its results or a
 * result without the assistant message that asked for it.
 */
public class NaruHistoryDropTest {

    private NaruSession session;
    private NaruTask task;

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @BeforeEach
    void setUp() {
        NaruWorkspace workspace = NaruTestModels.filtered(NaruWorkspace.of());
        NPath dir = NPath.ofTempFolder("naru-history-drop-" + System.nanoTime());
        workspace.projectDirectory(dir);
        session = workspace.newSession()
                .sessionDir(dir)
                .configureDefaults(false)
                .build();
        task = session.newTask(NaruTaskSpec.of().name("history-test"));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.stop();
        }
    }

    private NaruStmtResult drop(String argument) {
        NaruHistoryDirective directive = new NaruHistoryDirective();
        NaruDirectiveCallContext ctx = new NaruDirectiveCallContextImpl(
                "history", "delete " + argument, task);
        return task.invokeDirective(directive, ctx);
    }

    private void addToolExchange() {
        NaruToolCall first = new NaruToolCall("call-1", "file_read",
                java.util.Map.of("path", net.thevpc.nuts.elem.NElement.of("a.txt")));
        NaruToolCall second = new NaruToolCall("call-2", "file_read",
                java.util.Map.of("path", net.thevpc.nuts.elem.NElement.of("b.txt")));
        task.addHistory(NaruMessage.user("hello"));
        task.addHistory(NaruMessage.assistantWithToolCalls("", List.of(first, second)));
        task.addHistory(NaruMessage.tool("file_read", "call-1", "a"));
        task.addHistory(NaruMessage.tool("file_read", "call-2", "b"));
        task.addHistory(NaruMessage.user("next"));
    }

    @Test
    void droppingAToolResultAlsoDropsItsCallAndSiblingResults() {
        addToolExchange();

        NaruStmtResult result = drop("3"); // row 3 is the result of call-1

        assertEquals(0, result.exitCode(), String.valueOf(result.errorValue()));
        assertEquals(3, result.successValue().asIntValue().orElse(-1));
        assertEquals(List.of(NaruRole.user, NaruRole.user),
                task.history().stream().map(NaruMessage::getRole)
                        .filter(role -> role != NaruRole.engine)
                        .toList(),
                "the whole tool exchange must go, leaving the surrounding user turns");
    }

    @Test
    void droppingTheAssistantToolCallAlsoDropsEveryResult() {
        addToolExchange();

        NaruStmtResult result = drop("2"); // row 2 is the assistant message with the calls

        assertEquals(0, result.exitCode(), String.valueOf(result.errorValue()));
        assertEquals(3, result.successValue().asIntValue().orElse(-1));
        assertEquals(List.of(NaruRole.user, NaruRole.user),
                task.history().stream().map(NaruMessage::getRole)
                        .filter(role -> role != NaruRole.engine)
                        .toList());
    }

    @Test
    void dropIndexesTheDisplayedContextViewNotTheRawHistory() {
        task.addHistory(NaruMessage.engine("internal status line"));
        task.addHistory(NaruMessage.user("hello"));
        task.addHistory(NaruMessage.assistant("hi"));

        NaruStmtResult result = drop("1"); // first visible row is "hello", not the engine line

        assertEquals(0, result.exitCode(), String.valueOf(result.errorValue()));
        assertEquals(1, result.successValue().asIntValue().orElse(-1));
        assertTrue(task.history().stream().anyMatch(m -> m.getRole() == NaruRole.engine),
                "an internal engine line is not shown and must not be deleted through a visible index");
        assertEquals(List.of("hi"),
                task.history().stream()
                        .filter(m -> m.getRole() != NaruRole.engine)
                        .map(NaruMessage::getFilteredContent)
                        .toList());
    }
}
