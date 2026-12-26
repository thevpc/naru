package net.thevpc.naru.ext.tools.semantic.memory;

import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolTags;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.text.NText;

import java.util.List;

public class MemorySearchTool extends DefaultNaruTool {
    public MemorySearchTool() {
        super("memory_search", new String[]{NaruToolTags.DEV, NaruToolTags.SEMANTIC});
    }

    @Override
    public NText getDescription(NaruTask task) {
        return NText.ofPlain("Search durable project/session memory notes with cited results.");
    }

    @Override
    public NaruToolDefinition getDefinition(NaruTask task) {
        return new NaruToolDefinitionFunction(name(), getDescription(task),
                NaruToolParameter.string("query", "Search query", true).build(),
                NaruToolParameter.integer("top_k", "Maximum results (default 5)", false).build(),
                NaruToolParameter.string("scope", "project (default), session, or all", false).build());
    }

    @Override
    public String execute(NaruToolCallContext context) {
        String query = context.stringArg("query").orNull();
        if (query == null || query.isBlank()) return "ERROR: 'query' parameter is required.";
        Integer topK = context.intArg("top_k").orNull();
        if (topK == null || topK <= 0) topK = 5;
        String scopeArg = context.stringArg("scope").orNull();
        boolean sessionScope = "session".equalsIgnoreCase(scopeArg) || "all".equalsIgnoreCase(scopeArg);
        boolean includeProject = !"session".equalsIgnoreCase(scopeArg);
        NaruMemoryStore store = NaruMemoryStore.forTask(context.task());
        try {
            String scope = store.scopeKey(context.task(), sessionScope);
            List<MemoryMatch> matches = store.search(scope, includeProject, query, topK);
            if (matches.isEmpty()) return "No memory matches found for query: " + query;
            StringBuilder sb = new StringBuilder();
            sb.append("Memory results for: \"").append(query).append("\"\n\n");
            for (int i = 0; i < matches.size(); i++) {
                MemoryMatch m = matches.get(i);
                sb.append(String.format("[%d] score=%.2f | scope=%s | id=%s | source=%s | created=%s%n",
                        i + 1, m.score(), m.scope(), m.entry().id(),
                        m.entry().source().isEmpty() ? "<none>" : m.entry().source(), m.entry().createdAt()));
                sb.append(m.entry().text()).append("\n\n");
            }
            return sb.toString();
        } catch (RuntimeException e) {
            return "ERROR: " + e.getMessage();
        }
    }
}
