package net.thevpc.naru.ext.tools.llm;

import net.thevpc.naru.api.agent.*;
import net.thevpc.naru.api.model.NaruContextViews;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.registry.NaruDirectiveCallContext;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.util.NaruUtils;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.text.NTextStyle;
import net.thevpc.nuts.util.NStringBuilder;
import net.thevpc.nuts.util.NStringUtils;

import java.text.DecimalFormat;
import java.util.*;
import java.util.stream.Collectors;

public class NaruHistoryDirective extends NaruDirectiveBase {
    public NaruHistoryDirective() {
        super("history", "ai", "print or manipulate history");
        noCommand("list");
        register(new AbstractSubCommand("list", NText.ofPlain("list history"),
                new SubCommandHelp("[<n1>-<n2>]", "list history (user only) selected lines, or all")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeList(context, false, cmdLine);
            }
        });
        register(new AbstractSubCommand("all", NText.ofPlain("list all context history"),
                new SubCommandHelp("[<n1>-<n2>]", "list all context history (user only) selected lines, or all")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeList(context, true, cmdLine);
            }
        });
        register(new AbstractSubCommand("delete", NText.ofPlain("delete history lines"),
                new SubCommandHelp("[<n1>-<n2>]", "delete all context history selected lines")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeDrop(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("clear", NText.ofPlain("delete all history lines")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeClear(context, cmdLine);
            }
        });
        register(new AbstractSubCommand("trim", NText.ofPlain("trim history lines"),
                new SubCommandHelp("<count>", "trim <count> lines")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                return executeTrim(context, cmdLine);
            }
        });
    }

    public NaruStmtResult executeList(SubCommandContext context, boolean includeAll, NCmdLine cmdLine) {
        NaruTask task = context.task();
        List<NaruMessage> all = context.task().context(includeAll ? NaruSource.values() : new NaruSource[]{NaruSource.USER}).messages();
        Set<Integer> toShow = new HashSet<>();
        int historySize = all.size();
        while (!cmdLine.isEmpty()) {
            String a = cmdLine.next().get().image();
            for (String range : a.split(",;")) {
                range = range.trim();
                if (!range.isEmpty()) {
                    if (range.matches("[0-9]+")) {
                        toShow.add(Integer.parseInt(range) - 1);
                    } else if (range.matches("[0-9]+[-][0-9]+")) {
                        String[] ss = range.split("-");
                        int x = Integer.parseInt(ss[0]) - 1;
                        int y = Integer.parseInt(ss[1]);
                        if (x < 0) {
                            x = historySize + x;
                        }
                        if (y < 0) {
                            y = historySize + y + 1;
                        }
                        for (int i = x; i <= y; i++) {
                            toShow.add(i);
                        }
                    } else {
                        NMsg msg = NMsg.ofC("invalid position to drop", range).asError();
                        context.outln(msg);
                        return NaruStmtResult.ofError();
                    }
                }
            }
        }
        if (toShow.isEmpty()) {
            for (int i = 0; i < all.size(); i++) {
                NaruMessage a = all.get(i);
                logRow(i + 1, all.size(), a, task, context);
            }
        } else {
            List<Integer> bb = toShow.stream().sorted().collect(Collectors.toList());
            for (int k = 0; k < bb.size(); k++) {
                int i = bb.get(k);
                NaruMessage a = all.get(i);
                logRow(i + 1, all.size(), a, task, context);
            }
        }
        return NaruStmtResult.ofSuccess(NElement.of(context.out().filteredText()));
    }

    private void logRow(int rowIndex, int max, NaruMessage a, NaruTask task, SubCommandContext context) {
        int zeros = (int) Math.ceil(Math.log10(max));
        if (zeros <= 0) {
            zeros = 1;
        }
        DecimalFormat zformat = new DecimalFormat(NStringUtils.repeat("0", zeros));

        List<String> lines = NStringUtils.splitLines(a.getContent().toString());
        for (int j = 0; j < lines.size(); j++) {
            String line = lines.get(j);
            if (j == 0) {
                NMsg msg = NMsg.ofC("[%s] %s %-9s%s %s",
                        NMsg.ofStyledNumber(zformat.format(rowIndex)),
                        NMsg.ofStyled(agentIcon(a.getRole()), agentStyle(a.getRole())),
                        NMsg.ofStyled(a.getRole().name(), agentStyle(a.getRole())),
                        NMsg.ofStyled(">", agentStyle(a.getRole()))
                        , line);
                context.outln(msg);
            } else {
                NMsg msg = NMsg.ofC("        %s", line);
                context.outln(msg);
            }
        }
        List<NaruToolCall> toolCalls = a.getToolCalls();
        if (toolCalls != null) {
            for (NaruToolCall toolCall : toolCalls) {
                NMsg msg = NMsg.ofC("[%s] %s %-9s%s [require] %s",
                        NMsg.ofStyledNumber(zformat.format(rowIndex)),
                        NMsg.ofStyled(agentIcon(a.getRole()), agentStyle(a.getRole())),
                        NMsg.ofStyled(a.getRole().name(), agentStyle(a.getRole())),
                        NMsg.ofStyled(">", agentStyle(a.getRole()))
                        , toolCall.toString());
                context.outln(msg.toString());
            }
        }
    }

    private NTextStyle agentStyle(NaruRole a) {
        switch (a) {
            case assistant:
                return NTextStyle.primary2();
            case user:
                return NTextStyle.primary3();
            case system:
                return NTextStyle.primary4();
            case tool:
                return NTextStyle.primary5();
        }
        return null;
    }

    private String agentIcon(NaruRole a) {
        switch (a) {
            case assistant:
                return "\uD83E\uDDE0";
            case user:
                return "\uD83D\uDE4D";
            case system:
                return "\uD83D\uDE80";
            case tool:
                return "🔧";
        }
        return null;
    }

    public NaruStmtResult executeClear(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        int count = task.clearHistory();
        context.outln(NMsg.ofC("removed %s history messages", count));
        return NaruStmtResult.ofSuccess(NElement.of(count), null);
    }

    public NaruStmtResult executeDrop(SubCommandContext context, NCmdLine cmdLine) {
        if (cmdLine.isEmpty()) {
            return NaruStmtResult.ofSuccess();
        }
        NaruTask task = context.task();
        List<NaruUtils.LineRange> ranges = NaruUtils.parseRanges(cmdLine);
        List<NaruMessage> raw = task.history();
        // The rows shown by /history list are the context view, i.e. the same
        // messages minus engine/directive lines and items a summary covers.
        List<NaruMessage> visible = NaruContextViews.contextView(raw);
        int historySize = visible.size();
        Set<Integer> selected = NaruUtils.resolveIndexes(
                ranges.toArray(new NaruUtils.LineRange[0]), historySize);

        Set<Integer> rawIndexes = new LinkedHashSet<>();
        for (int visibleIndex : selected) {
            if (visibleIndex < 0 || visibleIndex >= visible.size()) {
                continue;
            }
            int rawIndex = identityIndexOf(raw, visible.get(visibleIndex));
            if (rawIndex >= 0) {
                rawIndexes.add(rawIndex);
            }
        }
        expandToolCallGroups(raw, rawIndexes);

        List<Integer> ordered = rawIndexes.stream()
                .sorted(Comparator.<Integer>naturalOrder().reversed())
                .collect(Collectors.toList());
        int removed = 0;
        for (int index : ordered) {
            if (task.removeHistoryAt(index)) {
                removed++;
            }
        }
        context.outln(NMsg.ofC("removed %s history messages", removed));
        return NaruStmtResult.ofSuccess(NElement.of(removed), null);
    }

    /**
     * The same message object may appear in the context view and the raw history;
     * matching by identity avoids confusing two equal-looking messages.
     */
    private static int identityIndexOf(List<NaruMessage> messages, NaruMessage wanted) {
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i) == wanted) {
                return i;
            }
        }
        return -1;
    }

    /**
     * A tool-call exchange is only valid as a whole: an assistant message carrying
     * calls and every tool result answering those calls. Deleting any member of the
     * group deletes the whole group, repeating to a fixed point because selecting a
     * result also selects its owner and therefore its owner's sibling results.
     */
    private static void expandToolCallGroups(List<NaruMessage> history, Set<Integer> indexes) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Integer index : new ArrayList<>(indexes)) {
                NaruMessage selected = history.get(index);
                if (selected.getRole() == NaruRole.assistant && selected.hasToolCalls()) {
                    for (NaruToolCall call : selected.getToolCalls()) {
                        String callId = call.getId();
                        if (callId == null || callId.isBlank()) {
                            continue;
                        }
                        for (int i = 0; i < history.size(); i++) {
                            NaruMessage candidate = history.get(i);
                            if (candidate.getRole() == NaruRole.tool
                                    && callId.equals(candidate.getToolCallId())) {
                                changed |= indexes.add(i);
                            }
                        }
                    }
                } else if (selected.getRole() == NaruRole.tool) {
                    String callId = selected.getToolCallId();
                    if (callId == null || callId.isBlank()) {
                        continue;
                    }
                    for (int i = 0; i < history.size(); i++) {
                        NaruMessage candidate = history.get(i);
                        if (candidate.getRole() == NaruRole.assistant && candidate.hasToolCalls()) {
                            for (NaruToolCall call : candidate.getToolCalls()) {
                                if (callId.equals(call.getId())) {
                                    changed |= indexes.add(i);
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }
    }


    public NaruStmtResult executeTrim(SubCommandContext context, NCmdLine cmdLine) {
        NaruTask task = context.task();
        while (!cmdLine.isEmpty()) {
            String a = cmdLine.next().get().image();
            if (a.matches("[0-9]+")) {
                int deleted = task.trimHistory(Integer.parseInt(a));
                context.outln(NMsg.ofC("removed %s history messages", deleted));
                return NaruStmtResult.ofSuccess(NElement.of(deleted), null);
            } else {
                NMsg msg = NMsg.ofC("invalid trim").asError();
                context.errln(msg);
                return NaruStmtResult.ofError(msg);
            }
        }
        int deleted = task.trimHistory(1024); // default trim
        context.outln(NMsg.ofC("removed %s history messages", deleted));
        return NaruStmtResult.ofSuccess(NElement.of(deleted), null);
    }
}