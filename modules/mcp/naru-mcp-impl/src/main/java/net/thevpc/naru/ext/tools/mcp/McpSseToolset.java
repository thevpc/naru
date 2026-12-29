package net.thevpc.naru.ext.tools.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruTool;
import net.thevpc.naru.api.registry.NaruToolset;
import net.thevpc.naru.api.registry.NaruHibernationPolicy;
import net.thevpc.nuts.elem.NObjectElement;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class McpSseToolset implements NaruToolset {

    private final String id;
    private final NObjectElement config;
    private McpSyncClient client;
    private List<NaruTool> tools;

    public McpSseToolset(String id, NObjectElement config) {
        this.id = id;
        this.config = config;
    }

    @Override
    public String id() {
        return id;
    }


    @Override
    public void open(NaruSession session) {
        String url = config.getStringValue("url").get();
        Map<String, String> headers = McpTransportSupport.headers(config);

        HttpClientSseClientTransport transport =
                HttpClientSseClientTransport.builder(url)
                        .customizeClient(builder -> {
                            // keep HTTP/1.1 compatibility for servers behind older proxies
                            builder.version(HttpClient.Version.HTTP_1_1);
                        })
                        .httpRequestCustomizer((builder, method, endpoint, body, context) -> {
                            for (Map.Entry<String, String> e : headers.entrySet()) {
                                builder.header(e.getKey(), e.getValue());
                            }
                        })
                        .build();

        client = McpClient.sync(transport).build();
        io.modelcontextprotocol.spec.McpSchema.InitializeResult initialized = client.initialize();
        List<NaruTool> all = new ArrayList<>(client.listTools().tools().stream()
                .map(t -> (NaruTool) new McpBackedTool(t, client))
                .collect(Collectors.toList()));
        all.addAll(McpResourcesAndPrompts.tools(client,
                initialized == null ? null : initialized.instructions()));
        tools = all;
    }

    @Override
    public List<NaruTool> tools() { return tools==null?Collections.emptyList():tools; }

    @Override public NaruHibernationPolicy hibernationPolicy() {
        return config.getBooleanValue("restartable").orElse(false)
                ? NaruHibernationPolicy.RESTARTABLE : NaruHibernationPolicy.PINS;
    }
    @Override public boolean hasLiveResource(NaruSession session) { return client != null; }
    @Override public void onHibernate(NaruSession session) {
        if (hibernationPolicy() == NaruHibernationPolicy.RESTARTABLE) close();
    }

    @Override
    public void close() { if (client != null) { client.close(); client = null; } tools = null; }
}
