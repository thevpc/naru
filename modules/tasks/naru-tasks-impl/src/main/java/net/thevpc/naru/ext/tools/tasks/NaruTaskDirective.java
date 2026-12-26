package net.thevpc.naru.ext.tools.tasks;

import net.thevpc.naru.api.agent.*;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruRunTrace;
import net.thevpc.naru.api.task.NaruTaskStackFrame;
import net.thevpc.naru.api.task.NaruTaskStackItem;
import net.thevpc.naru.api.registry.NaruDirectiveBase;
import net.thevpc.naru.api.util.NaruUtils;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NLiteral;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public class NaruTaskDirective extends NaruDirectiveBase {
    public NaruTaskDirective() {
        super("task", "task", "manage tasks", "tasks", "t");
        noCommand("list");
        register(new AbstractSubCommand("tree", NText.ofPlain("show the run trace tree"),
                new SubCommandHelp("[<id>]", "show the task tree with status, model, history/tool counts and errors")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                Long id = null;
                if (!cmdLine.isEmpty()) {
                    id = NLiteral.of(cmdLine.next().get().image()).asLong().orNull();
                }
                NaruRunTrace trace = NaruRunTrace.snapshot(context.task().session());
                if (id != null) {
                    NaruRunTrace.Node node = trace.find(id);
                    if (node == null) {
                        context.outln(NMsg.ofC("task not found %s", id));
                        return NaruStmtResult.ofError(NMsg.ofC("task not found %s", id));
                    }
                    String text = trace.formatPlain(node);
                    context.outln(text);
                    return NaruStmtResult.ofSuccess(node.toElement());
                }
                String text = trace.formatPlain();
                if (text.isEmpty()) text = "(no tasks)";
                context.outln(text);
                return NaruStmtResult.ofSuccess(trace.toElement());
            }
        });
        register(new AbstractSubCommand("current", NText.ofPlain("display current task")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                NaruTask task = context.task();

                context.outln( NMsg.ofC("Current Task :%s%s %s (%s) %s %s %s %s %s",
                        taskFlags(task) + " ",
                        task.id(),
                        task.parentId() < 0 ? "" : task.parentId(),
                        NaruUtils.timeAgo(task.creationTime()),
                        task.isFg() ? NMsg.ofStyledPrimary1("FG") : NMsg.ofStyledPrimary2("BG"),
                        task.taskMode(),
                        task.status(),
                        task.schedulerMode(),
                        task.name()
                ));
                return NaruStmtResult.ofSuccess(NElement.of(task.id()));
            }
        });
        register(new AbstractSubCommand("list", NText.ofPlain("list current tasks")) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                NaruTask ctask = context.task();
                int index = 1;
                NaruSession session = context.task().session();
                for (NaruTask task : session.tasks()) {
                    context.outln( NMsg.ofC("[%s]%s%s %s %s (%s) %s %s %s %s %s", index,
                            ctask.id() == task.id() ? " * " : " ",
                            taskFlags(task) + " ",
                            task.id(),
                            task.parentId() < 0 ? "" : task.parentId(),
                            NaruUtils.timeAgo(task.creationTime()),
                            task.isFg() ? NMsg.ofStyledPrimary1("FG") : NMsg.ofStyledPrimary2("BG"),
                            task.taskMode(),
                            task.status(),
                            task.schedulerMode(),
                            task.name()
                    ));
                    index++;
                }
                return NaruStmtResult.ofSuccess(
                        NElement.of(session.tasks().stream().mapToLong(x -> x.id()).toArray())
                );
            }
        });
        register(new AbstractSubCommand("kill", NText.ofPlain("kill one or more tasks"),
                new SubCommandHelp("<id>...", "kills tasks of with the provided task ids")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                if (cmdLine.isEmpty()) {
                    return NaruStmtResult.ofSuccess();
                }
                NaruTask task = context.task();
                List<Long> collected = new ArrayList<>();
                while (!cmdLine.isEmpty()) {
                    long a = NLiteral.of(cmdLine.next().get().image()).asLong().orElse(-1L);
                    if (a >= 0) {
                        NaruTask t = task.session().findTask(a).orNull();
                        if (t == null) {
                            context.outln( NMsg.ofC("task not found %s", a));
                        } else {
                            t.kill();
                            collected.add(t.id());
                            context.outln( NMsg.ofC("task killed %s", a));
                        }
                    }
                }
                context.outln( NMsg.ofC("killed %s " + (collected.size() == 1 ? "task" : "tasks"), collected.size()));
                return NaruStmtResult.ofSuccess(
                        NElement.of(collected.stream().mapToLong(x -> x).toArray())
                );
            }
        });
        register(new AbstractSubCommand("hold", NText.ofPlain("hold one or more tasks"),
                new SubCommandHelp("<id>...", "hold (pause) tasks of with the provided task ids")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                if (cmdLine.isEmpty()) {
                    return NaruStmtResult.ofSuccess();
                }
                NaruTask task = context.task();

                List<Long> collected = new ArrayList<>();
                while (!cmdLine.isEmpty()) {
                    long a = NLiteral.of(cmdLine.next().get().image()).asLong().orElse(-1L);
                    if (a >= 0) {
                        NaruTask t = task.session().findTask(a).orNull();
                        if (t == null) {
                            context.outln( NMsg.ofC("task not found %s", a));
                        } else {
                            if (t.isHeld()) {
                                context.outln( NMsg.ofC("task already hold %s", a));
                            } else {
                                t.hold();
                                collected.add(t.id());
                                context.outln( NMsg.ofC("task hold %s", a));
                            }
                        }
                    }
                }

                context.outln( NMsg.ofC("killed %s " + (collected.size() == 1 ? "task" : "tasks"), collected.size()));
                return NaruStmtResult.ofSuccess(NElement.of(collected.stream().mapToLong(x -> x).toArray()));
            }
        });
        register(new AbstractSubCommand("unhold", NText.ofPlain("unhold one or more tasks"),
                new SubCommandHelp("<id>...", "unhold (pause) tasks of with the provided task ids")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                if (cmdLine.isEmpty()) {
                    return NaruStmtResult.ofSuccess();
                }
                NaruTask task = context.task();
                List<Long> collected = new ArrayList<>();
                while (!cmdLine.isEmpty()) {
                    long a = NLiteral.of(cmdLine.next().get().image()).asLong().orElse(-1L);
                    if (a >= 0) {
                        NaruTask t = task.session().findTask(a).orNull();
                        if (t == null) {
                            context.outln( NMsg.ofC("task not found %s", a));
                        } else {
                            if (!t.isHeld()) {
                                context.outln( NMsg.ofC("task is not hold %s", a));
                            } else {
                                t.unhold();
                                collected.add(t.id());
                                context.outln( NMsg.ofC("task killed %s", a));
                            }
                        }
                    }
                }
                context.outln( NMsg.ofC("unhold %s " + (collected.size() == 1 ? "task" : "tasks"), collected.size()));
                return NaruStmtResult.ofSuccess(NElement.of(collected.stream().mapToLong(x -> x).toArray()));
            }
        });

        register(new AbstractSubCommand("stacktrace", NText.ofPlain("show stacktrace of one or more tasks"),
                new SubCommandHelp("[<id>...]", "show stacktrace of the given task ids\nwhen no id is provided, shows stacktrace of the current task")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                List<String> collected = new ArrayList<>();
                if (cmdLine.isEmpty()) {
                    NaruTask task = context.task();
                    int index = 1;
                    for (NaruTaskStackItem naruTaskStackItem : task.stacktrace()) {
                        NMsg msg = NMsg.ofC("[%s] %s <%s> %s", index, naruTaskStackItem.index(), naruTaskStackItem.name(), naruTaskStackItem.instruction());
                        context.outln( msg);
                        collected.add(msg.toString());
                        index++;
                    }
                } else {
                    NaruTask task = context.task();
                    int count = 0;
                    while (!cmdLine.isEmpty()) {
                        long a = NLiteral.of(cmdLine.next().get().image()).asLong().orElse(-1L);
                        if (a >= 0) {
                            NaruTask t = task.session().findTask(a).orNull();
                            if (t == null) {
                                context.outln( NMsg.ofC("task not found %s", a));
                            } else {
                                count++;
                                int index = 1;
                                context.outln( NMsg.ofC("Task %s", t.id()));
                                collected.add(NMsg.ofC("Task %s", t.id()).toString());
                                for (NaruTaskStackItem naruTaskStackItem : t.stacktrace()) {
                                    context.outln( NMsg.ofC("[%s] %s <%s> %s", index, naruTaskStackItem.index(), naruTaskStackItem.name(), naruTaskStackItem.instruction()));
                                    collected.add(NMsg.ofC("[%s] %s <%s> %s", index, naruTaskStackItem.index(), naruTaskStackItem.name(), naruTaskStackItem.instruction()).toString());
                                    index++;
                                }
                            }
                        }
                    }
                    context.outln( NMsg.ofC("stacks of %s " + (count == 1 ? "task" : "tasks"), count));
                }
                return NaruStmtResult.ofSuccess(NElement.of(collected.stream().toArray(String[]::new)));
            }
        });
        register(new AbstractSubCommand("frames", NText.ofPlain("show frames (all debug infos, including vars, params...) of one or more tasks"),
                new SubCommandHelp("[<id>...]", "show frames (all debug infos, including vars, params...) of the given task ids\nwhen no id is provided, shows frames of the current task")
        ) {
            @Override
            public NaruStmtResult execute(SubCommandContext context, NCmdLine cmdLine) {
                List<String> collected = new ArrayList<>();
                if (cmdLine.isEmpty()) {
                    NaruTask task = context.task();
                    int index = 1;
                    for (NaruTaskStackFrame item : task.stackFrames()) {
                        context.outln( NMsg.ofC("[%s] %s <%s> %s", index, item.index(), item.name(), item.instruction()));
                        collected.add(NMsg.ofC("[%s] %s <%s> %s", index, item.index(), item.name(), item.instruction()).toString());
                        context.outln( NMsg.ofC("\tparams : %s", item.params().size()));
                        collected.add(NMsg.ofC("\tparams : %s", item.params().size()).toString());
                        for (Map.Entry<String, NElement> e : item.params().entrySet().stream().sorted(Comparator.comparing(x -> x.getKey())).toList()) {
                            context.outln( NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())));
                            collected.add(NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())).toString());
                        }
                        context.outln( NMsg.ofC("\tlocal vars :%s", item.localVars().size()));
                        for (Map.Entry<String, NElement> e : item.localVars().entrySet().stream().sorted(Comparator.comparing(x -> x.getKey())).toList()) {
                            context.outln( NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())));
                            collected.add(NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())).toString());
                        }
                        index++;
                    }
                } else {
                    NaruTask task = context.task();
                    int count = 0;
                    while (!cmdLine.isEmpty()) {
                        long a = NLiteral.of(cmdLine.next().get().image()).asLong().orElse(-1L);
                        if (a >= 0) {
                            NaruTask t = task.session().findTask(a).orNull();
                            if (t == null) {
                                context.outln( NMsg.ofC("task not found %s", a));
                            } else {
                                count++;
                                int index = 1;
                                for (NaruTaskStackFrame item : t.stackFrames()) {
                                    context.outln( NMsg.ofC("[%s] %s <%s> %s", index, item.index(), item.name(), item.instruction()));
                                    collected.add(NMsg.ofC("[%s] %s <%s> %s", index, item.index(), item.name(), item.instruction()).toString());
                                    context.outln( NMsg.ofC("\tparams : %s", item.params().size()));
                                    collected.add(NMsg.ofC("\tparams : %s", item.params().size()).toString());
                                    for (Map.Entry<String, NElement> e : item.params().entrySet().stream().sorted(Comparator.comparing(x -> x.getKey())).toList()) {
                                        context.outln( NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())));
                                        collected.add(NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())).toString());
                                    }
                                    context.outln( NMsg.ofC("\tlocal vars :%s", item.localVars().size()));
                                    collected.add(NMsg.ofC("\tlocal vars :%s", item.localVars().size()).toString());
                                    for (Map.Entry<String, NElement> e : item.localVars().entrySet().stream().sorted(Comparator.comparing(x -> x.getKey())).toList()) {
                                        context.outln( NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())));
                                        collected.add(NMsg.ofC("\t\t %s = %s", e.getKey(), NaruUtils.plainValue(e.getValue())).toString());
                                    }
                                    index++;
                                }
                            }
                        }
                    }
                    context.outln( NMsg.ofC("frames of %s " + (count == 1 ? "task" : "tasks"), count));
                }
                return NaruStmtResult.ofSuccess(NElement.of(collected.stream().toArray(String[]::new)));
            }
        });
    }


    private static String taskFlags(NaruTask task) {
        StringBuilder sb = new StringBuilder();
        if (task.isHeld()) {
            sb.append("H");
        } else {
            sb.append(".");
        }
        if (task.isFg()) {
            sb.append("F");
        } else {
            sb.append(".");
        }
        switch (task.taskMode()) {
            case INTERACTIVE:
                sb.append("I");
                break;
            case BATCH:
                sb.append(".");
                break;
            default: {
                sb.append(".");
            }
        }
        switch (task.status()) {
            case DONE:
                sb.append("D");
                break;
            case RUNNING:
                sb.append(".");
                break;
            case READY:
                sb.append("R");
                break;
            case KILLED:
                sb.append("K");
                break;
            case FAILED:
                sb.append("F");
                break;
            case BLOCKED_ON_INPUT:
                sb.append("I");
                break;
            case BLOCKED_ON_EVENT:
                sb.append("E");
                break;
            default: {
                sb.append(".");
            }
        }
        switch (task.schedulerMode()) {
            case AUTO:
                sb.append(".");
                break;
            case STEP:
                sb.append("S");
                break;
            case THROTTLED:
                sb.append("T");
                break;
            default: {
                sb.append(".");
            }
        }
        return sb.toString();
    }

}
