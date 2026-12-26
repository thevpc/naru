package net.thevpc.naru.ext.tools.sessions;

import net.thevpc.naru.api.agent.*;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.registry.NaruDirectiveCallContext;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.title.NaruSessionTitler;
import net.thevpc.naru.api.title.NaruTitleException;
import net.thevpc.naru.api.title.NaruTitleRequest;
import net.thevpc.naru.api.util.NaruUtils;
import net.thevpc.naru.api.store.NaruSessionIntegrity;
import net.thevpc.naru.api.store.NaruSessionIntegrityReport;
import net.thevpc.naru.api.store.NaruRestoreResult;
import net.thevpc.naru.api.store.NaruSessionVersionStore;
import net.thevpc.naru.api.store.NaruVersionRef;
import net.thevpc.naru.api.store.NaruSessionScope;
import net.thevpc.naru.api.store.NaruSessionStore;
import net.thevpc.nuts.cmdline.*;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.util.*;
import java.util.function.Function;

/**
 * {@code /session}: manage the current session and the sessions saved for this project.
 *
 * <p>Most subcommands act on the current session. They also accept {@code --id <prefix>}
 * and/or {@code --name <name>} to act on another session instead: a running session is
 * preferred, and when none matches, a session saved on disk is edited in place. Ids are
 * UUIDs and a unique prefix is enough; an ambiguous prefix resolves to nothing rather than
 * to a guess, the same rule {@code /plan} uses.
 */
public class NaruSessionDirective extends NaruDirectiveBase {
    public NaruSessionDirective() {
        super("session", "session", "manage sessions", "sessions");
        noCommand("list");
        register(new AbstractSubCommand("current", NText.ofPlain("show current session"),
                new SubCommandHelp("[--id=<prefix>] [--name=<name>]", "show one session; defaults to the current one")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeCurrent(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("list", NText.ofPlain("list saved sessions")
                , new SubCommandHelp("", "list the sessions saved for this project")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeList(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("verify", NText.ofPlain("verify a saved session's integrity"),
                new SubCommandHelp("[--repair] [--id=<prefix>|--name=<name>]",
                        "check message references and task history; --repair drops dangling references only")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeVerify(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("rename", NText.ofPlain("rename a session")
                , new SubCommandHelp("<name> [--id=<prefix>|--name=<name>]", "give a session a name (or a new one) and save it; defaults to the current session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeRename(context, cmdLine);
            }
        });

        register(new AbstractSubCommand("title", NText.ofPlain("generate a session title with a model")
                , new SubCommandHelp("[--id=<prefix>|--name=<name>] [--model=<provider/model>]",
                        "regenerate the session's name from its stored history and keep it; "
                                + "overrides any existing name")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeTitle(context, cmdLine);
            }
        });

        register(new AbstractSubCommand("public", NText.ofPlain("change session visibility to public"),
                new SubCommandHelp("[--id=<prefix>|--name=<name>]", "make a session public; defaults to the current session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeChangeVisibility(NaruVisibility.PUBLIC, context, cmdLine);
            }
        });
        register(new AbstractSubCommand("private", NText.ofPlain("change session visibility to private"),
                new SubCommandHelp("[--id=<prefix>|--name=<name>]", "make a session private; defaults to the current session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeChangeVisibility(NaruVisibility.PRIVATE, context, cmdLine);
            }
        });
        register(new AbstractSubCommand("delete", NText.ofPlain("delete session")
                , new SubCommandHelp("<name>...", "delete session by name")
                , new SubCommandHelp("[--id=<prefix>|--name=<name>]", "delete one session selected by id or name")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeDelete(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("purge", NText.ofPlain("purge all sessions")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executePurge(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("load", NText.ofPlain("load session by name (or path)")
                , new SubCommandHelp("<name>...", "load session by name")
                , new SubCommandHelp("[--id=<prefix>|--name=<name>]", "load the session selected by id or name")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeLoad(context, cmdLine);
            }
        });
//        register(new AbstractSubCommand("reload", NText.ofPlain("reload current session")
//                , new SubCommandHelp("", "re-read this session from the store, "
//                + "or start a fresh one if it was never saved. "
//                + "changes made since the last write are discarded")
//        ) {
//            @Override
//            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
//                return executeReload(context, cmdLine);
//            }
//        });
        register(new AbstractSubCommand("restore", NText.ofPlain("restore from the store"),
                new SubCommandHelp("[--id=<prefix>|--name=<name>]", "restore a running session from the store; defaults to the current session"),
                new SubCommandHelp("<version> [--id=<prefix>|--name=<name>]", "restore a committed version into a running session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeRestore(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("versions", NText.ofPlain("list committed session versions"),
                new SubCommandHelp("[--id=<prefix>|--name=<name>]", "list committed versions, newest first; defaults to the current session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeVersions(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("commit", NText.ofPlain("commit a session version"),
                new SubCommandHelp("[<reason>...] [--label=<label>] [--id=<prefix>|--name=<name>]",
                        "save and commit the running session as a restore point")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeCommit(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("label", NText.ofPlain("label a committed version"),
                new SubCommandHelp("<version> <label>... [--id=<prefix>|--name=<name>]",
                        "give a committed version a human label")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeLabelVersion(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("diff", NText.ofPlain("compare two committed versions"),
                new SubCommandHelp("<from> <to> [--id=<prefix>|--name=<name>]",
                        "show the task-level difference between two committed versions")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeDiffVersions(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("save", NText.ofPlain("save session")
                , new SubCommandHelp("[--id=<prefix>|--name=<name>]", "write the current session to the store; "
                        + "names belong to /session rename and /session title")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeSave(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("new", NText.ofPlain("start a new session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeNew(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("reset", NText.ofPlain("reset current session"),
                new SubCommandHelp("[--id=<prefix>|--name=<name>]", "reset a running session; defaults to the current session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeReset(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("copy", NText.ofPlain("copy a session to a new session"),
                new SubCommandHelp("[--id=<prefix>|--name=<name>]", "copy a running session; defaults to the current session")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeCopy(context, cmdLine);
            }
        });
    }

    /**
     * Accept the terse {@code -id}/{@code -name} spellings the same way as {@code --id}/
     * {@code --name}. Nuts' cmdline parser reads {@code -id} as the flags {@code -i} and
     * {@code -d}, so the alias has to be rewritten before parsing, not after.
     */
    @Override
    public NaruStmtResult execute(NaruDirectiveCallContext context) {
        final String argument = context.argument();
        final String normalized = normalizeTargetOptions(argument);
        if (normalized != null && !normalized.equals(argument)) {
            final NaruDirectiveCallContext base = context;
            context = new NaruDirectiveCallContext() {
                @Override
                public String name() {
                    return base.name();
                }

                @Override
                public String argument() {
                    return normalized;
                }

                @Override
                public NaruTask task() {
                    return base.task();
                }

            };
        }
        return super.execute(context);
    }

    private static String normalizeTargetOptions(String argument) {
        if (argument == null || (argument.indexOf("-id") < 0 && argument.indexOf("-name") < 0)) {
            return argument;
        }
        return argument
                .replaceAll("(^|\\s)-id(?=\\s|=|$)", "$1--id")
                .replaceAll("(^|\\s)-name(?=\\s|=|$)", "$1--name");
    }

    // ── session selection (--id / --name) ───────────────────────────────────────

    /**
     * The selector arguments common to every applicable subcommand: the id/name options
     * plus whatever positional words the subcommand itself takes.
     */
    private static final class TargetArgs {
        String id;
        String name;
        /** {@code --model=} for {@code /session title}; ignored by every other subcommand. */
        String model;
        /** {@code --label=} for {@code /session commit}; ignored by every other subcommand. */
        String versionLabel;
        boolean repair;
        String error;
        final List<String> positionals = new ArrayList<>();

        boolean hasSelector() {
            return !NBlankable.isBlank(id) || !NBlankable.isBlank(name);
        }

        String selectorText() {
            List<String> parts = new ArrayList<>();
            if (!NBlankable.isBlank(id)) {
                parts.add("id=" + id);
            }
            if (!NBlankable.isBlank(name)) {
                parts.add("name=" + name);
            }
            return String.join(" ", parts);
        }
    }

    /**
         * One resolved session: its uuid, a display name, and — depending on where it was found —
         * the live session or the saved catalog entry. At least one of {@code live}/{@code saved}
         * is non-null, and {@code live} is preferred when both exist.
         */
        private record SessionTarget(String uuid, String name, NaruSession live, NaruResourceInfo saved) {

        String displayName() {
                String n = name;
                if (NBlankable.isBlank(n) && saved != null) {
                    n = saved.getName();
                }
                // A session always has a name now, so the only way to reach here is a live
                // session that was stopping while it was being resolved: show the uuid rather
                // than a sentinel, which is the one thing the label is allowed to fall back to.
                return NBlankable.isBlank(n) ? uuid : n;
            }
        }

    private TargetArgs parseTargetArgs(NaruTask task, NCmdLine cmdLine) {
        TargetArgs ta = new TargetArgs();
        while (!cmdLine.isEmpty()) {
            NArg a = cmdLine.peek().get();
            if (a.isOption()) {
                if (a.key().equals("--id")) {
                    cmdLine.next();
                    ta.id = optionValue(cmdLine, a);
                    if (NBlankable.isBlank(ta.id)) {
                        ta.error = "missing value for " + a.image();
                        return ta;
                    }
                } else if (a.key().equals("--name")) {
                    cmdLine.next();
                    ta.name = optionValue(cmdLine, a);
                    if (NBlankable.isBlank(ta.name)) {
                        ta.error = "missing value for " + a.image();
                        return ta;
                    }
                } else if (a.key().equals("--model")) {
                    cmdLine.next();
                    ta.model = optionValue(cmdLine, a);
                    if (NBlankable.isBlank(ta.model)) {
                        ta.error = "missing value for " + a.image();
                        return ta;
                    }
                } else if (a.key().equals("--label")) {
                    cmdLine.next();
                    ta.versionLabel = optionValue(cmdLine, a);
                    if (NBlankable.isBlank(ta.versionLabel)) {
                        ta.error = "missing value for " + a.image();
                        return ta;
                    }
                } else if (a.key().equals("--repair")) {
                    ta.repair = a.booleanValue();
                    cmdLine.next();
                } else {
                    ta.error = "unknown option " + a.image();
                    return ta;
                }
            } else {
                ta.positionals.add(cmdLine.next().get().image());
            }
        }
        return ta;
    }

    /**
     * The value of an option, whether it was written {@code --id=aa} or {@code --id aa}.
     * Nuts binds only the first form during parsing, so the second is consumed here.
     */
    private static String optionValue(NCmdLine cmdLine, NArg option) {
        String value = option.getStringValue().orNull();
        if (value != null) {
            return value;
        }
        if (cmdLine.hasNext()) {
            NArg next = cmdLine.peek().get();
            if (next.isNonOption()) {
                return cmdLine.next().get().image();
            }
        }
        return null;
    }

    /**
     * Resolves the target session. With no selector this is the current session; otherwise a
     * running session is preferred and a session saved on disk is the fallback. An id may be
     * any unique prefix of the uuid.
     */
    private SessionTarget resolveTarget(NaruTask task, TargetArgs ta) {
        NaruSession current = task.session();
        List<NaruResourceInfo> saved = current.sessionStoreManager().list();
        if (!ta.hasSelector()) {
            return new SessionTarget(current.uuid(), current.name(), current, findSaved(saved, current.uuid()));
        }

        Map<String, SessionTarget> all = new LinkedHashMap<>();
        addTarget(all, new SessionTarget(current.uuid(), safeName(current), current, findSaved(saved, current.uuid())));
        NaruWorkspace agent = current.agent();
        if (agent != null) {
            for (NaruSession s : agent.sessions()) {
                if (s == null || s.uuid() == null) {
                    continue;
                }
                addTarget(all, new SessionTarget(s.uuid(), safeName(s), s, findSaved(saved, s.uuid())));
            }
        }
        for (NaruResourceInfo info : saved) {
            if (info.getUuid() == null) {
                continue;
            }
            addTarget(all, new SessionTarget(info.getUuid(), info.getName(), null, info));
        }

        List<SessionTarget> matches = new ArrayList<>();
        for (SessionTarget t : all.values()) {
            if (!NBlankable.isBlank(ta.id) && !idMatches(t.uuid, ta.id)) {
                continue;
            }
            if (!NBlankable.isBlank(ta.name) && !nameMatches(t.name, ta.name)) {
                continue;
            }
            matches.add(t);
        }
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("session not found: " + ta.selectorText());
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException(
                    "ambiguous session " + ta.selectorText() + ": " + describeMatches(matches));
        }
        return matches.get(0);
    }

    private NaruStmtResult withTarget(SubCommandContext context, NaruTask task, TargetArgs ta, Function<SessionTarget, NaruStmtResult> body) {
        SessionTarget target;
        try {
            target = resolveTarget(task, ta);
        } catch (IllegalArgumentException e) {
            return fail(context, e.getMessage());
        }
        return body.apply(target);
    }

    private NaruStmtResult fail(SubCommandContext context, String message) {
        context.outln(NMsg.ofC("%s", message).asError());
        // The reason travels on the result too: a caller that only inspects the statement --
        // a script reading lastError, a test, the desktop's command runner -- would otherwise
        // learn that something failed and nothing about what.
        return NaruStmtResult.ofError(NMsg.ofC("%s", message));
    }

    private static String safeName(NaruSession session) {
        try {
            return session.name();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void addTarget(Map<String, SessionTarget> all, SessionTarget target) {
        // current/live targets are added first, so a saved-only duplicate never wins
        all.putIfAbsent(target.uuid, target);
    }

    private static NaruResourceInfo findSaved(List<NaruResourceInfo> list, String uuid) {
        for (NaruResourceInfo info : list) {
            if (Objects.equals(info.getUuid(), uuid)) {
                return info;
            }
        }
        return null;
    }

    private static boolean idMatches(String uuid, String id) {
        return uuid != null && uuid.toLowerCase().startsWith(id.trim().toLowerCase());
    }

    private static boolean nameMatches(String name, String selector) {
        return name != null && name.trim().equalsIgnoreCase(selector.trim());
    }

    private static String describeMatches(List<SessionTarget> matches) {
        List<String> parts = new ArrayList<>();
        for (SessionTarget t : matches) {
            parts.add(t.uuid + " (" + t.displayName() + ")");
        }
        return String.join(", ", parts);
    }

    /**
     * Rejects {@code --id}/{@code --name} on a subcommand that acts on every session or on
     * the current one only, instead of silently ignoring them.
     */
    private NaruStmtResult rejectTargetSelectors(SubCommandContext context, NCmdLine cmdLine, String subCommand) {
        while (!cmdLine.isEmpty()) {
            NArg a = cmdLine.peek().get();
            if (a.isOption() && (a.key().equals("--id") || a.key().equals("--name"))) {
                return fail(context, NMsg.ofC("/session %s does not accept %s",
                        subCommand, a.key()).toString());
            }
            cmdLine.next();
        }
        return null;
    }

    private boolean renameTarget(NaruTask task, SessionTarget target, String newName) {
        if (target.live != null) {
            // one call sets name and source together, so a rename can never leave a live
            // session holding a USER name the titler still thinks it may overwrite
            target.live.rename(newName, NaruSessionNameSource.USER);
            return true;
        }
        return task.session().sessionStoreManager().rename(target.uuid, newName);
    }

    // ── autocomplete ─────────────────────────────────────────────────────────────

    /**
     * The subcommands that accept {@code --id}/{@code --name}: completion has to offer
     * session ids/names as their values, and only for these.
     */
    private static final Set<String> TARGET_SUBCOMMANDS = Set.of(
            "current", "save", "restore", "reset", "copy",
            "public", "private", "delete", "rename", "title", "load",
            "versions", "commit", "label", "diff");

    /**
     * Subcommands whose positional words name sessions rather than being free text.
     */
    private static final Set<String> POSITIONAL_IS_SESSION = Set.of("delete", "load");

    /**
     * Completion for {@code /session <sub> ...}: delegates subcommand-name completion to
     * the base class, and for a target-aware subcommand completes the id/name values
     * (whether written {@code --id=<prefix>} or {@code --id <prefix>}) from the same
     * live-plus-saved universe the command resolves against.
     */
    @Override
    public NArgCompleteResult resolveCandidates(NCmdLine cmdLine, NArgCompletePosition pos, NaruSession session) {
        String[] words = cmdLine.toStringArray();
        int wordIndex = pos.wordIndex();
        if (wordIndex >= 2 && words.length > 1 && TARGET_SUBCOMMANDS.contains(words[1])) {
            return targetCandidates(cmdLine, pos, session, POSITIONAL_IS_SESSION.contains(words[1]));
        }
        return super.resolveCandidates(cmdLine, pos, session);
    }

    private NArgCompleteResult targetCandidates(NCmdLine cmdLine, NArgCompletePosition pos,
                                                NaruSession session, boolean positionalIsSession) {
        List<NArgCompleteCandidate> candidates = new ArrayList<>();
        String[] words = cmdLine.toStringArray();
        int wordIndex = pos.wordIndex();
        String currentArg = wordIndex < words.length ? words[wordIndex] : "";
        String previous = wordIndex > 0 && wordIndex - 1 < words.length ? words[wordIndex - 1] : null;

        List<String> names = new ArrayList<>();
        List<String> uuids = new ArrayList<>();
        collectSessionIds(session, names, uuids);

        if (currentArg.startsWith("--id=")) {
            addMatching(candidates, uuids, currentArg.substring("--id=".length()), "--id=");
            return NArgCompleteResult.ofCandidates(candidates);
        }
        if (currentArg.startsWith("--name=")) {
            addMatching(candidates, names, currentArg.substring("--name=".length()), "--name=");
            return NArgCompleteResult.ofCandidates(candidates);
        }
        if ("--id".equals(previous)) {
            addMatching(candidates, uuids, currentArg, "");
            return NArgCompleteResult.ofCandidates(candidates);
        }
        if ("--name".equals(previous)) {
            addMatching(candidates, names, currentArg, "");
            return NArgCompleteResult.ofCandidates(candidates);
        }
        if (currentArg.startsWith("-")) {
            addCandidates(candidates, currentArg, "--id", "--id=", "--name", "--name=");
            return NArgCompleteResult.ofCandidates(candidates);
        }
        if (positionalIsSession) {
            addMatching(candidates, names, currentArg, "");
            addMatching(candidates, uuids, currentArg, "");
        }
        addCandidates(candidates, currentArg, "--id", "--name");
        return NArgCompleteResult.ofCandidates(candidates);
    }

    /**
     * The live-plus-saved session universe, de-duplicated by uuid with the live name
     * winning. Split into names and uuids because a value typed after {@code --name} must
     * not offer uuids and vice versa.
     */
    private static void collectSessionIds(NaruSession session, List<String> names, List<String> uuids) {
        Set<String> seenNames = new LinkedHashSet<>();
        Set<String> seenUuids = new LinkedHashSet<>();
        addSessionId(session, names, uuids, seenNames, seenUuids);
        NaruWorkspace agent = session.agent();
        if (agent != null) {
            for (NaruSession s : agent.sessions()) {
                addSessionId(s, names, uuids, seenNames, seenUuids);
            }
        }
        for (NaruResourceInfo info : session.sessionStoreManager().list()) {
            if (info.getUuid() != null && seenUuids.add(info.getUuid()) && !info.getUuid().isEmpty()) {
                uuids.add(info.getUuid());
            }
            String n = info.getName();
            if (n != null && !n.isEmpty() && seenNames.add(n)) {
                names.add(n);
            }
        }
    }

    private static void addSessionId(NaruSession s,
                                     List<String> names, List<String> uuids,
                                     Set<String> seenNames, Set<String> seenUuids) {
        if (s == null || s.uuid() == null || s.uuid().isEmpty()) {
            return;
        }
        if (seenUuids.add(s.uuid())) {
            uuids.add(s.uuid());
        }
        String n = safeName(s);
        if (n != null && !n.isEmpty() && seenNames.add(n)) {
            names.add(n);
        }
    }

    private void addMatching(List<NArgCompleteCandidate> candidates, List<String> values,
                             String prefix, String valuePrefix) {
        String p = prefix == null ? "" : prefix;
        for (String v : values) {
            if (v.toLowerCase().startsWith(p.toLowerCase())) {
                candidates.add(NArgCompleteCandidate.of(valuePrefix + v));
            }
        }
    }


    public NaruStmtResult executeList(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        NaruStmtResult rejected = rejectTargetSelectors(context, cmdLine, "list");
        if (rejected != null) {
            return rejected;
        }

        NaruSession current = task.session();
        List<NaruResourceInfo> saved = current.sessionStoreManager().list();
        // current first, then every other running session, then the saved-only ones. A
        // uuid is listed once: a session that is both live and saved shows its live state.
        List<NaruSession> running = new ArrayList<>();
        Set<String> runningUuids = new LinkedHashSet<>();
        NaruWorkspace agent = current.agent();
        if (agent != null) {
            for (NaruSession s : agent.sessions()) {
                if (s != null && s.uuid() != null && runningUuids.add(s.uuid())) {
                    running.add(s);
                }
            }
        }

        int index = 1;
        Set<String> shown = new LinkedHashSet<>();
        logSessionRow(context, index++, current, findSaved(saved, current.uuid()), true, current.isRunning());
        shown.add(current.uuid());
        for (NaruSession s : running) {
            if (shown.contains(s.uuid())) {
                continue;
            }
            logSessionRow(context, index++, s, findSaved(saved, s.uuid()), false, true);
            shown.add(s.uuid());
        }
        for (NaruResourceInfo info : saved) {
            if (info.getUuid() == null || shown.contains(info.getUuid())) {
                continue;
            }
            logSessionRow(context, index++, null, info, false, false);
            shown.add(info.getUuid());
        }
        return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
    }

    /**
     * One /session list row. {@code *} marks the current session, the visibility and the
     * {@code live, N tasks} / {@code saved} state make liveness explicit, and an unknown
     * age prints {@code (unknown)} rather than the empty {@code ()} a null instant used
     * to produce.
     */
    private void logSessionRow(SubCommandContext context, int index,
                               NaruSession live, NaruResourceInfo saved,
                               boolean current, boolean running) {
        String uuid = live != null ? live.uuid() : saved.getUuid();
        String name = live != null ? safeName(live) : saved.getName();
        if (NBlankable.isBlank(name)) {
            name = uuid;
        }
        NaruVisibility visibility = live != null ? live.getVisibility() : saved.getMode();
        String age = NaruUtils.timeAgo(live != null ? live.modificationInstant() : saved.getModificationInstant());
        if (NBlankable.isBlank(age)) {
            age = "unknown";
        }
        String state;
        if (running) {
            int taskCount = liveTaskCount(live);
            state = "live, " + taskCount + (taskCount == 1 ? " task" : " tasks");
        } else if (saved != null) {
            state = "saved";
        } else {
            state = "not saved";
        }
        NMsg msg = NMsg.ofC("[%s]%s %s %s %s %s (%s)",
                index,
                current ? NMsg.ofStyledPrimary1(" *") : "  ",
                NMsg.ofStyledString(name),
                NMsg.ofStyledPrimary3(uuid),
                NMsg.ofStyledKeyword(visibility == null ? "?" : visibility.name().toLowerCase()),
                NMsg.ofStyledKeyword(state),
                NMsg.ofStyledPale(age)
        );
        context.outln(msg);
    }

    private static int liveTaskCount(NaruSession session) {
        if (session == null) {
            return 0;
        }
        try {
            List<NaruTask> tasks = session.tasks();
            return tasks == null ? 0 : tasks.size();
        } catch (RuntimeException e) {
            // a session that is stopping mid-listing is not an error worth failing on
            return 0;
        }
    }


    public NaruStmtResult executePurge(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        NaruStmtResult rejected = rejectTargetSelectors(context, cmdLine, "purge");
        if (rejected != null) {
            return rejected;
        }
        int count = task.session().sessionStoreManager().purge();
        context.outln(NMsg.ofC("purged %s sessions", count));
        return NaruStmtResult.ofSuccess(NElement.of(count));
    }

    public NaruStmtResult executeDelete(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        if (!ta.hasSelector() && ta.positionals.isEmpty()) {
            return NaruStmtResult.ofSuccess();
        }

        NaruSessionStoreManager sm = task.session().sessionStoreManager();
        List<String> uuids = new ArrayList<>();
        if (ta.hasSelector()) {
            SessionTarget target;
            try {
                target = resolveTarget(task, ta);
            } catch (IllegalArgumentException e) {
                return fail(context, e.getMessage());
            }
            uuids.add(target.uuid);
        }
        for (String a : ta.positionals) {
            String uuid = sm.findByUuidOrName(a);
            if (uuid == null) {
                context.outln(NMsg.ofC("session not found %s", a));
            } else {
                uuids.add(uuid);
            }
        }

        int count = 0;
        for (String uuid : new LinkedHashSet<>(uuids)) {
            if (sm.delete(uuid)) {
                count++;
            }
        }
        context.outln(NMsg.ofC("removed %s sessions", count));
        return NaruStmtResult.ofSuccess(NElement.of(count));
    }

//    public NaruStmtResult executeReload(SubCommandContext context, NCmdLine cmdLine) {
//        NaruTask task = context.task();
//        task.session().reload();
//        context.task().log(NaruLogMode.PROGRESS, NMsg.ofC("Reloaded session."));
//        return NaruStmtResult.ofSuccess();
//    }

    public NaruStmtResult executeLoad(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        NaruSessionStoreManager sm = task.session().sessionStoreManager();
        String uuid;
        if (ta.hasSelector()) {
            SessionTarget target;
            try {
                target = resolveTarget(task, ta);
            } catch (IllegalArgumentException e) {
                return fail(context, e.getMessage());
            }
            uuid = target.uuid;
        } else {
            String name = ta.positionals.isEmpty() ? null : ta.positionals.get(0);
            if (NBlankable.isBlank(name)) {
                name = "main";
            }
            uuid = sm.findByUuidOrName(name);
        }
        if (uuid == null) {
            String label = ta.hasSelector() ? ta.selectorText()
                    : (ta.positionals.isEmpty() ? "main" : ta.positionals.get(0));
            NMsg msg = NMsg.ofC("session not found %s", label);
            context.errln(msg);
            return NaruStmtResult.ofError(msg);
        }
        task.session().load(uuid);
        context.outln(NMsg.ofC("Loaded session: %s", task.session().name()));
        return NaruStmtResult.ofSuccess();
    }

    public NaruStmtResult executeRestore(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        if (ta.positionals.size() > 1) {
            return fail(context, "/session restore takes at most one version; usage: /session restore [<version>]");
        }
        String version = ta.positionals.isEmpty() ? null : ta.positionals.get(0);
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                return fail(context, NMsg.ofC(
                        "session %s is not running; /session restore needs a running session",
                        target.uuid).toString());
            }
            if (version == null) {
                target.live.restoreFromStore();
                context.outln(NMsg.ofC("Restored session: %s", target.live.name()));
                return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
            }
            try {
                NaruRestoreResult result = target.live.versionStore().restore(version);
                context.outln(NMsg.ofC("Restored version %s: %s/%s tasks, %s messages%s",
                        result.version(), result.tasksRestored(), result.tasksTotal(),
                        result.messagesRestored(),
                        result.problems().isEmpty() ? "" : " — " + String.join("; ", result.problems())));
                return result.problems().isEmpty()
                        ? NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()))
                        : NaruStmtResult.ofError(NMsg.ofC("version restore had %s problem(s): %s",
                        result.problems().size(), String.join("; ", result.problems())));
            } catch (RuntimeException e) {
                return fail(context, e.getMessage() == null ? String.valueOf(e) : e.getMessage());
            }
        });
    }

    public NaruStmtResult executeVersions(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        if (!ta.positionals.isEmpty()) {
            return fail(context, "/session versions takes no positional arguments");
        }
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                return fail(context, NMsg.ofC(
                        "session %s is not running; /session versions needs a running session",
                        target.uuid).toString());
            }
            try {
                NaruSessionVersionStore store = target.live.versionStore();
                List<NaruVersionRef> versions = store.list();
                if (versions.isEmpty()) {
                    context.outln(NMsg.ofC("No committed versions for %s.", target.displayName()));
                } else {
                    for (NaruVersionRef v : versions) {
                        context.outln(NMsg.ofC("#%s%s%s%s",
                                v.seq(),
                                v.isHead() ? " HEAD" : "",
                                v.label() == null || v.label().isBlank() ? "" : " [" + v.label() + "]",
                                v.reason() == null || v.reason().isBlank() ? "" : " — " + v.reason()));
                    }
                }
                return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
            } catch (RuntimeException e) {
                return fail(context, e.getMessage() == null ? String.valueOf(e) : e.getMessage());
            }
        });
    }

    public NaruStmtResult executeCommit(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        String reason = ta.positionals.isEmpty() ? null : String.join(" ", ta.positionals);
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                return fail(context, NMsg.ofC(
                        "session %s is not running; /session commit needs a running session",
                        target.uuid).toString());
            }
            try {
                target.live.save();
                NaruVersionRef v = target.live.versionStore().commit(reason, ta.versionLabel);
                context.outln(NMsg.ofC("Committed version #%s%s",
                        v.seq(),
                        v.label() == null || v.label().isBlank() ? "" : " [" + v.label() + "]"));
                return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
            } catch (RuntimeException e) {
                return fail(context, e.getMessage() == null ? String.valueOf(e) : e.getMessage());
            }
        });
    }

    public NaruStmtResult executeLabelVersion(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        if (ta.positionals.size() < 2) {
            return fail(context, "usage: /session label <version> <label>");
        }
        String version = ta.positionals.get(0);
        String label = String.join(" ", ta.positionals.subList(1, ta.positionals.size()));
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                return fail(context, NMsg.ofC(
                        "session %s is not running; /session label needs a running session",
                        target.uuid).toString());
            }
            try {
                NaruVersionRef v = target.live.versionStore().label(version, label);
                context.outln(NMsg.ofC("Labeled version #%s as %s", v.seq(), v.label()));
                return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
            } catch (RuntimeException e) {
                return fail(context, e.getMessage() == null ? String.valueOf(e) : e.getMessage());
            }
        });
    }

    public NaruStmtResult executeDiffVersions(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        if (ta.positionals.size() != 2) {
            return fail(context, "usage: /session diff <from> <to>");
        }
        String from = ta.positionals.get(0);
        String to = ta.positionals.get(1);
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                return fail(context, NMsg.ofC(
                        "session %s is not running; /session diff needs a running session",
                        target.uuid).toString());
            }
            try {
                NaruRestoreResult.Diff diff = target.live.versionStore().diff(from, to);
                if (diff.isEmpty()) {
                    context.outln(NMsg.ofC("No differences between %s and %s.", from, to));
                } else {
                    for (String added : diff.added()) {
                        context.outln(NMsg.ofC("+ %s", added));
                    }
                    for (String removed : diff.removed()) {
                        context.outln(NMsg.ofC("- %s", removed));
                    }
                    for (Map.Entry<String, String> changed : new TreeMap<>(diff.changed()).entrySet()) {
                        context.outln(NMsg.ofC("~ %s — %s", changed.getKey(), changed.getValue()));
                    }
                }
                return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
            } catch (RuntimeException e) {
                return fail(context, e.getMessage() == null ? String.valueOf(e) : e.getMessage());
            }
        });
    }

    public NaruStmtResult executeSave(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        if (!ta.positionals.isEmpty()) {
            // save used to take a name and, when it got none, ask a model to guess one. Both
            // jobs have their own subcommand now, so a word here is a mistake worth naming
            // rather than a thing to silently write into the session.
            return fail(context, "/session save takes no name; use /session rename <name> "
                    + "or /session title");
        }
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                // a session that only lives in the catalog is, by definition, already saved
                context.outln(NMsg.ofC("Saved session: %s",
                        NMsg.ofStyledString(target.displayName())));
                return NaruStmtResult.ofSuccess();
            }
            target.live.save();
            context.outln(NMsg.ofC("Saved session: %s",
                    NMsg.ofStyledString(target.live.name())));
            return NaruStmtResult.ofSuccess();
        });
    }

    /**
     * {@code /session title [target] [--model=<provider/model>]}: ask a model for the session's
     * name from what is already stored, and keep the answer whatever was there before.
     *
     * <p>Unlike the automatic trigger this reports its failure, because the user asked for the
     * title and is entitled to know which models were tried and what each one did instead.
     */
    public NaruStmtResult executeTitle(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        if (!ta.positionals.isEmpty()) {
            return fail(context, "/session title takes no name; use /session rename <name>");
        }
        return withTarget(context, task, ta, target -> {
            NaruSession live = target.live;
            if (live == null) {
                // Reading a stored history is a task-level job and the catalog keeps only the
                // header, so regeneration asks for the session to be open rather than guess at
                // a title from a uuid.
                return fail(context, NMsg.ofC(
                        "session %s is not open in this process; /session title needs a running "
                                + "session to read its history from. Open it with /session load "
                                + "--id=%s first.", target.uuid, target.uuid).toString());
            }
            NaruTask transport = live == task.session() ? task : mainTaskOf(live);
            if (transport == null) {
                return fail(context, NMsg.ofC(
                        "session %s has no task to read a title from", target.uuid).toString());
            }
            NaruSessionTitler titler = live.registry()
                    .extension(NaruSessionTitler.EXTENSION, NaruSessionTitler.class).orNull();
            if (titler == null) {
                return fail(context, NMsg.ofC(
                        "no titling extension is installed, so session %s cannot be titled",
                        target.uuid).toString());
            }
            NaruTitleRequest request = NaruTitleRequest.excerpt(live, transport);
            if (!NBlankable.isBlank(ta.model)) {
                request = request.withModel(ta.model);
            }
            try {
                String title = titler.regenerate(request);
                context.outln(NMsg.ofC("Titled session %s as %s",
                        target.uuid, NMsg.ofStyledString(title)));
                return NaruStmtResult.ofSuccess(NElement.of(title));
            } catch (NaruTitleException e) {
                // the name is left exactly as it was; only the reason travels
                NMsg msg = NMsg.ofC("%s", e.getMessage());
                context.errln(msg.asError());
                return NaruStmtResult.ofError(msg);
            }
        });
    }

    /** The task a titling call reads its history from: the one the user is talking through. */
    private static NaruTask mainTaskOf(NaruSession session) {
        NaruTask fg = session.findTask(session.foregroundTaskId()).orNull();
        if (fg != null) {
            return fg;
        }
        List<NaruTask> tasks = session.tasks();
        return tasks.isEmpty() ? null : tasks.get(0);
    }

    public NaruStmtResult executeRename(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        String newName;
        try {
            newName = NaruSessionNames.normalize(String.join(" ", ta.positionals));
        } catch (RuntimeException e) {
            // the reason, not the rejected text: an empty name must not print as an empty name
            NMsg msg = NMsg.ofC("invalid session name: %s", e.getMessage());
            context.errln(msg.asError());
            return NaruStmtResult.ofError(msg);
        }
        return withTarget(context, task, ta, target -> {
            if (!renameTarget(task, target, newName)) {
                return fail(context, NMsg.ofC("session not found %s", target.uuid).toString());
            }
            NMsg msg = NMsg.ofC("Renamed session %s (%s) to %s",
                    NMsg.ofStyledString(target.displayName()), target.uuid, NMsg.ofStyledString(newName));
            context.outln(msg);
            return NaruStmtResult.ofSuccess(NElement.of(true));
        });
    }

    public NaruStmtResult executeNew(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        NaruStmtResult rejected = rejectTargetSelectors(context, cmdLine, "new");
        if (rejected != null) {
            return rejected;
        }
        task.session().reset(false);
        context.outln(NMsg.ofC("new session."));
        return NaruStmtResult.ofSuccess();
    }

    public NaruStmtResult executeReset(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                return fail(context, NMsg.ofC(
                        "session %s is not running; /session reset needs a running session",
                        target.uuid).toString());
            }
            target.live.reset(true);
            context.outln(NMsg.ofC("reset session."));
            return NaruStmtResult.ofSuccess();
        });
    }

    public NaruStmtResult executeCopy(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        return withTarget(context, task, ta, target -> {
            if (target.live == null) {
                return fail(context, NMsg.ofC(
                        "session %s is not running; /session copy needs a running session",
                        target.uuid).toString());
            }
            target.live.copy();
            context.outln(NMsg.ofC("Loaded session copy : %s", target.live.name()));
            return NaruStmtResult.ofSuccess();
        });
    }

    public NaruStmtResult executeVerify(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) return fail(context, ta.error);
        if (!ta.positionals.isEmpty()) {
            return fail(context, "/session verify takes no positional arguments");
        }
        return withTarget(context, task, ta, target -> {
            NaruSessionStore store;
            try {
                store = task.session().sessionStoreManager().sessionStore();
            } catch (RuntimeException e) {
                return fail(context, "no session store: " + e.getMessage());
            }
            NaruSessionScope scope = store.scopeOf(target.uuid).orNull();
            if (scope == null) {
                return fail(context, "session " + target.uuid + " is not saved in the store");
            }
            NaruSessionIntegrityReport report = NaruSessionIntegrity.verify(store, target.uuid, scope);
            if (ta.repair && !report.clean()) {
                report = NaruSessionIntegrity.repair(store, target.uuid, scope);
            }
            String summary = report.summary();
            context.outln(NMsg.ofC("%s", summary));
            for (NaruSessionIntegrityReport.Issue issue : report.issues()) {
                context.outln(NMsg.ofC("  [%s] task=%d%s: %s", issue.kind(), issue.taskId(),
                        issue.messageId() == null ? "" : " message=" + issue.messageId(), issue.detail()));
            }
            if (!report.clean()) {
                return NaruStmtResult.of(NElement.of(summary), 1);
            }
            return NaruStmtResult.ofSuccess(report.toElement());
        });
    }

    public NaruStmtResult executeCurrent(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        return withTarget(context, task, ta, target -> {
            NMsg msg = ta.hasSelector()
                    ? NMsg.ofC("Session: %s (%s)", target.displayName(), target.uuid)
                    : NMsg.ofC("Current session: %s (%s)", target.displayName(), target.uuid);
            context.outln(msg);
            return NaruStmtResult.ofSuccess(NElement.of(target.uuid));
        });
    }

    public NaruStmtResult executeChangeVisibility(NaruVisibility makePublic, SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        TargetArgs ta = parseTargetArgs(task, cmdLine);
        if (ta.error != null) {
            return fail(context, ta.error);
        }
        return withTarget(context, task, ta, target -> {
            if (target.live != null) {
                if (target.live.getVisibility() != makePublic) {
                    target.live.setVisibility(makePublic);
                    target.live.save();
                }
            } else {
                if (!task.session().sessionStoreManager().setVisibility(target.uuid, makePublic)) {
                    return fail(context, NMsg.ofC("session not found %s", target.uuid).toString());
                }
            }
            NMsg msg = NMsg.ofC("make session %s %s: %s (%s)",
                    target.displayName(),
                    makePublic == NaruVisibility.PUBLIC ? "public" : "private",
                    target.uuid,
                    target.live != null ? "running" : "saved");
            context.outln(msg);
            return NaruStmtResult.ofSuccess();
        });
    }

}
