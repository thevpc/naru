package net.thevpc.naru.ext.tools.semantic.memory;

import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolTags;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.text.NText;

public class MemoryAddTool extends DefaultNaruTool {
    public MemoryAddTool() {
        super("memory_add", new String[]{NaruToolTags.DEV, NaruToolTags.SEMANTIC});
    }

    @Override
    public NText getDescription(NaruTask task) {
        return NText.ofPlain("Store a durable project or session memory note for later cited retrieval.");
    }

    @Override
    public NaruToolDefinition getDefinition(NaruTask task) {
        return new NaruToolDefinitionFunction(name(), getDescription(task),
                NaruToolParameter.string("text", "The note text to remember", true).build(),
                NaruToolParameter.string("source", "Optional source/citation path or URL", false).build(),
                NaruToolParameter.string("scope", "project (default) or session", false).build());
    }

    @Override
    public String execute(NaruToolCallContext context) {
        String text = context.stringArg("text").orNull();
        if (text == null || text.isBlank()) return "ERROR: 'text' parameter is required.";
        String source = context.stringArg("source").orNull();
        String scopeArg = context.stringArg("scope").orNull();
        boolean sessionScope = "session".equalsIgnoreCase(scopeArg);
        NaruMemoryStore store = NaruMemoryStore.forTask(context.task());
        try {
            String scope = store.scopeKey(context.task(), sessionScope);
            String id = store.add(scope, text, source);
            return "STORED " + id + " in " + scope + " memory" + (source == null ? "" : " (source=" + source + ")");
        } catch (RuntimeException e) {
            return "ERROR: " + e.getMessage();
        }
    }
}
