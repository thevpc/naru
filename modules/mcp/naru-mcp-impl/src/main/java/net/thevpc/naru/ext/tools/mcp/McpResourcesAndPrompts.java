package net.thevpc.naru.ext.tools.mcp;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolTags;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.util.NaruUtils;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Model-facing bridges for the non-tool MCP primitives: resources and prompts.
 * They live beside the tool bridge so a server's full surface is reachable through the
 * same tool gate and permission system.
 */
final class McpResourcesAndPrompts {

    private McpResourcesAndPrompts() {
    }

    static List<net.thevpc.naru.api.registry.NaruTool> tools(McpSyncClient client, String serverInstructions) {
        List<net.thevpc.naru.api.registry.NaruTool> out = new ArrayList<>();
        out.add(new ListResourcesTool(client));
        out.add(new ReadResourceTool(client));
        out.add(new ListPromptsTool(client));
        out.add(new GetPromptTool(client));
        if (!NBlankable.isBlank(serverInstructions)) {
            out.add(new InstructionsTool(serverInstructions));
        }
        return out;
    }

    private abstract static class BaseBridge extends DefaultNaruTool {
        final McpSyncClient client;

        BaseBridge(String name, McpSyncClient client, String description) {
            super(name, new String[]{NaruToolTags.MCP});
            this.client = client;
        }
    }

    static final class ListResourcesTool extends BaseBridge {
        ListResourcesTool(McpSyncClient client) {
            super("mcp_list_resources", client, "List resources offered by the MCP server");
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("List the resources and resource templates exposed by this MCP server.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task).toString());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String denied = McpBackedTool.denied(context.task(), name());
            if (denied != null) return denied;
            try {
                McpSchema.ListResourcesResult resources = client.listResources();
                McpSchema.ListResourceTemplatesResult templates = client.listResourceTemplates();
                StringBuilder sb = new StringBuilder();
                List<McpSchema.Resource> rs = resources == null ? List.of() : resources.resources();
                if (rs.isEmpty()) {
                    sb.append("No MCP resources.\n");
                } else {
                    for (McpSchema.Resource r : rs) {
                        sb.append("- ").append(r.uri());
                        if (!NBlankable.isBlank(r.name())) sb.append(" | ").append(r.name());
                        if (!NBlankable.isBlank(r.mimeType())) sb.append(" | ").append(r.mimeType());
                        if (!NBlankable.isBlank(r.description())) sb.append(" | ").append(r.description());
                        sb.append('\n');
                    }
                }
                List<McpSchema.ResourceTemplate> ts = templates == null ? List.of() : templates.resourceTemplates();
                if (ts != null && !ts.isEmpty()) {
                    sb.append("Resource templates:\n");
                    for (McpSchema.ResourceTemplate t : ts) {
                        sb.append("- ").append(t.uriTemplate());
                        if (!NBlankable.isBlank(t.name())) sb.append(" | ").append(t.name());
                        if (!NBlankable.isBlank(t.description())) sb.append(" | ").append(t.description());
                        sb.append('\n');
                    }
                }
                return sb.toString().trim();
            } catch (RuntimeException ex) {
                return "ERROR: MCP list_resources failed: " + ex.getMessage();
            }
        }
    }

    static final class ReadResourceTool extends BaseBridge {
        ReadResourceTool(McpSyncClient client) {
            super("mcp_read_resource", client, "Read one MCP resource by URI");
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Read the MCP resource with the given URI and return its contents.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task).toString(),
                    NaruToolParameter.string("uri", "Resource URI", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String denied = McpBackedTool.denied(context.task(), name());
            if (denied != null) return denied;
            String uri = context.stringArg("uri").orNull();
            if (NBlankable.isBlank(uri)) return "ERROR: 'uri' is required.";
            String resourceDenied = McpBackedTool.denied(context.task(),
                    NaruResourceType.of("mcp-resource"), uri, NaruAction.READ);
            if (resourceDenied != null) return resourceDenied;
            try {
                McpSchema.ReadResourceResult result = client.readResource(
                        new McpSchema.ReadResourceRequest(uri));
                List<McpSchema.ResourceContents> contents = result == null ? null : result.contents();
                if (contents == null || contents.isEmpty()) return "MCP resource is empty: " + uri;
                StringBuilder sb = new StringBuilder();
                for (McpSchema.ResourceContents c : contents) {
                    if (c instanceof McpSchema.TextResourceContents t) {
                        sb.append(t.text() == null ? "" : t.text());
                    } else if (c instanceof McpSchema.BlobResourceContents b) {
                        sb.append("[binary resource ").append(b.uri());
                        if (!NBlankable.isBlank(b.mimeType())) sb.append("; ").append(b.mimeType());
                        sb.append("; base64 ").append(b.blob() == null ? 0 : b.blob().length())
                                .append(" chars]\n").append(b.blob() == null ? "" : b.blob());
                    } else {
                        sb.append(NElementWriter.ofJson().formatPlain(NElement.of(String.valueOf(c))));
                    }
                    if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
                }
                return sb.toString().trim();
            } catch (RuntimeException ex) {
                return "ERROR: MCP read_resource failed: " + ex.getMessage();
            }
        }
    }

    static final class ListPromptsTool extends BaseBridge {
        ListPromptsTool(McpSyncClient client) {
            super("mcp_list_prompts", client, "List prompts offered by the MCP server");
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("List the prompt templates exposed by this MCP server, with their arguments.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task).toString());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String denied = McpBackedTool.denied(context.task(), name());
            if (denied != null) return denied;
            try {
                McpSchema.ListPromptsResult result = client.listPrompts();
                List<McpSchema.Prompt> prompts = result == null ? null : result.prompts();
                if (prompts == null || prompts.isEmpty()) return "No MCP prompts.";
                StringBuilder sb = new StringBuilder();
                for (McpSchema.Prompt p : prompts) {
                    sb.append("- ").append(p.name());
                    if (!NBlankable.isBlank(p.description())) sb.append(" | ").append(p.description());
                    List<McpSchema.PromptArgument> args = p.arguments();
                    if (args != null && !args.isEmpty()) {
                        sb.append(" | args: ");
                        sb.append(args.stream().map(a -> a.name()
                                        + (Boolean.TRUE.equals(a.required()) ? "*" : ""))
                                .collect(Collectors.joining(", ")));
                    }
                    sb.append('\n');
                }
                return sb.toString().trim();
            } catch (RuntimeException ex) {
                return "ERROR: MCP list_prompts failed: " + ex.getMessage();
            }
        }
    }

    static final class GetPromptTool extends BaseBridge {
        GetPromptTool(McpSyncClient client) {
            super("mcp_get_prompt", client, "Render one MCP prompt by name");
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Fetch and render an MCP prompt template with the given name and arguments.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task).toString(),
                    NaruToolParameter.string("name", "Prompt name", true).build(),
                    NaruToolParameter.object("arguments", "Prompt arguments", false).build());
        }

        @SuppressWarnings("unchecked")
        @Override
        public String execute(NaruToolCallContext context) {
            String denied = McpBackedTool.denied(context.task(), name());
            if (denied != null) return denied;
            String name = context.stringArg("name").orNull();
            if (NBlankable.isBlank(name)) return "ERROR: 'name' is required.";
            String promptDenied = McpBackedTool.denied(context.task(),
                    NaruResourceType.of("mcp-prompt"), name, NaruAction.READ);
            if (promptDenied != null) return promptDenied;
            Map<String, Object> args = new LinkedHashMap<>();
            NElement rawArgs = context.arg("arguments").orNull();
            if (rawArgs != null && !rawArgs.isNull()) {
                Object plain = NaruUtils.plainValue(rawArgs);
                if (plain instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> e : map.entrySet()) {
                        if (e.getKey() != null) {
                            args.put(String.valueOf(e.getKey()),
                                    e.getValue() == null ? null : String.valueOf(e.getValue() instanceof String s ? s : e.getValue()));
                        }
                    }
                }
            }
            try {
                McpSchema.GetPromptResult result = client.getPrompt(
                        new McpSchema.GetPromptRequest(name, args));
                StringBuilder sb = new StringBuilder();
                if (result != null && !NBlankable.isBlank(result.description())) {
                    sb.append(result.description()).append("\n\n");
                }
                if (result != null && result.messages() != null) {
                    for (McpSchema.PromptMessage m : result.messages()) {
                        sb.append(m.role() == null ? "user" : m.role().name().toLowerCase())
                                .append(": ");
                        if (m.content() instanceof McpSchema.TextContent t) {
                            sb.append(t.text() == null ? "" : t.text());
                        } else if (m.content() instanceof McpSchema.EmbeddedResource er
                                && er.resource() instanceof McpSchema.TextResourceContents tr) {
                            sb.append("[resource ").append(tr.uri()).append("]\n")
                                    .append(tr.text() == null ? "" : tr.text());
                        } else {
                            sb.append(String.valueOf(m.content()));
                        }
                        sb.append("\n\n");
                    }
                }
                return sb.toString().trim();
            } catch (RuntimeException ex) {
                return "ERROR: MCP get_prompt failed: " + ex.getMessage();
            }
        }
    }

    static final class InstructionsTool extends BaseBridge {
        private final String instructions;

        InstructionsTool(String instructions) {
            super("mcp_instructions", null, "MCP server instructions");
            this.instructions = instructions;
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Return the usage instructions published by the MCP server during initialization.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task).toString());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String denied = McpBackedTool.denied(context.task(), name());
            if (denied != null) return denied;
            return instructions;
        }
    }
}
