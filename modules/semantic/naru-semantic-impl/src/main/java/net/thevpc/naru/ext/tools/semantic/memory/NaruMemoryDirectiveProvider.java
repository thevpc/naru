package net.thevpc.naru.ext.tools.semantic.memory;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.registry.NaruDirectiveProviderBase;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;

import java.util.ArrayList;
import java.util.List;

/** {@code /memory add|search|list|clear} over the persistent memory store. */
public class NaruMemoryDirectiveProvider extends NaruDirectiveProviderBase {
    public NaruMemoryDirectiveProvider() {
        super("memory");
        registerDirective(new NaruMemoryDirective());
    }

    public static class NaruMemoryDirective extends NaruDirectiveBase {
        public NaruMemoryDirective() {
            super("memory", "ai", "manage persistent cited memory");
            noCommand("search");
            register(new AbstractSubCommand("add", NText.ofPlain("store a memory note"),
                    new SubCommandHelp("<text> [--source=<path|url>] [--session]", "save a note to project memory (or --session)")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    List<String> words = new ArrayList<>();
                    String source = null;
                    boolean session = false;
                    while (cmdLine.hasNext()) {
                        String tok = cmdLine.next().get().image();
                        if ("--session".equals(tok)) session = true;
                        else if (tok.startsWith("--source=")) source = tok.substring("--source=".length());
                        else words.add(tok);
                    }
                    String text = String.join(" ", words).trim();
                    if (text.isEmpty()) return fail(context, "usage: /memory add <text> [--source=<path>] [--session]");
                    try {
                        NaruMemoryStore store = NaruMemoryStore.forTask(context.task());
                        String scope = store.scopeKey(context.task(), session);
                        String id = store.add(scope, text, source);
                        String msg = "stored " + id + " in " + scope + " memory"
                                + (source == null ? "" : " (source=" + source + ")");
                        context.outln(NMsg.ofC("%s", msg));
                        return NaruStmtResult.ofSuccess(NElement.of(id));
                    } catch (RuntimeException e) {
                        return fail(context, e.getMessage());
                    }
                }
            });
            register(new AbstractSubCommand("search", NText.ofPlain("search memory notes"),
                    new SubCommandHelp("<query> [--top=<n>] [--session|--all]", "search project (default), session, or both")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    List<String> words = new ArrayList<>();
                    int top = 5;
                    boolean session = false;
                    boolean includeProject = true;
                    while (cmdLine.hasNext()) {
                        String tok = cmdLine.next().get().image();
                        if ("--session".equals(tok)) { session = true; includeProject = false; }
                        else if ("--all".equals(tok)) { session = true; includeProject = true; }
                        else if (tok.startsWith("--top=")) {
                            try { top = Integer.parseInt(tok.substring("--top=".length())); }
                            catch (RuntimeException e) { return fail(context, "invalid --top value"); }
                        } else words.add(tok);
                    }
                    String query = String.join(" ", words).trim();
                    if (query.isEmpty()) return fail(context, "usage: /memory search <query> [--top=<n>] [--session|--all]");
                    try {
                        NaruMemoryStore store = NaruMemoryStore.forTask(context.task());
                        String scope = store.scopeKey(context.task(), session);
                        List<MemoryMatch> matches = store.search(scope, includeProject, query, Math.max(1, top));
                        if (matches.isEmpty()) {
                            context.outln(NMsg.ofC("no memory matches for '%s'", query));
                            return NaruStmtResult.ofSuccess(NElement.of(""));
                        }
                        for (int i = 0; i < matches.size(); i++) {
                            MemoryMatch m = matches.get(i);
                            context.outln(NMsg.ofC("[%d] score=%.2f | scope=%s | id=%s | source=%s\n%s",
                                    i + 1, m.score(), m.scope(), m.entry().id(),
                                    m.entry().source().isEmpty() ? "<none>" : m.entry().source(),
                                    m.entry().text()));
                        }
                        return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                    } catch (RuntimeException e) {
                        return fail(context, e.getMessage());
                    }
                }
            });
            register(new AbstractSubCommand("list", NText.ofPlain("list memory notes"),
                    new SubCommandHelp("[--session]", "list project memory (or session memory)")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    boolean session = false;
                    while (cmdLine.hasNext()) {
                        String tok = cmdLine.next().get().image();
                        if ("--session".equals(tok)) session = true;
                    }
                    try {
                        NaruMemoryStore store = NaruMemoryStore.forTask(context.task());
                        String scope = store.scopeKey(context.task(), session);
                        List<MemoryEntry> entries = store.entries(scope);
                        if (entries.isEmpty()) {
                            context.outln(NMsg.ofC("no entries in %s memory", scope));
                            return NaruStmtResult.ofSuccess(NElement.of(""));
                        }
                        for (MemoryEntry e : entries) {
                            context.outln(NMsg.ofC("%s  source=%s  created=%s  %s",
                                    e.id(), e.source().isEmpty() ? "<none>" : e.source(),
                                    e.createdAt(), e.text()));
                        }
                        return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
                    } catch (RuntimeException e) {
                        return fail(context, e.getMessage());
                    }
                }
            });
            register(new AbstractSubCommand("clear", NText.ofPlain("clear memory scope"),
                    new SubCommandHelp("[--session]", "delete project memory (or session memory)")) {
                @Override
                public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                    boolean session = false;
                    while (cmdLine.hasNext()) {
                        String tok = cmdLine.next().get().image();
                        if ("--session".equals(tok)) session = true;
                    }
                    try {
                        NaruMemoryStore store = NaruMemoryStore.forTask(context.task());
                        String scope = store.scopeKey(context.task(), session);
                        int removed = store.clear(scope);
                        context.outln(NMsg.ofC("cleared %d entries from %s memory", removed, scope));
                        return NaruStmtResult.ofSuccess(NElement.of(removed));
                    } catch (RuntimeException e) {
                        return fail(context, e.getMessage());
                    }
                }
            });
        }

        private static NaruStmtResult fail(SubCommandContext context, String message) {
            context.outln(NMsg.ofC("Error: %s", message).asError());
            return NaruStmtResult.ofError(NMsg.ofC("Error: %s", message));
        }
    }
}
