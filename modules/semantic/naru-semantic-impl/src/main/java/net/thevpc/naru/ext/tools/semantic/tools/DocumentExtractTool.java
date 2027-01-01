package net.thevpc.naru.ext.tools.semantic.tools;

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
import net.thevpc.naru.ext.tools.semantic.document.DocumentTextExtractor;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.nio.file.Path;

/** Extracts readable text from text, HTML, PDF and OOXML (DOCX/PPTX/XLSX) files. */
public class DocumentExtractTool extends DefaultNaruTool {

    public static final int DEFAULT_MAX_CHARS = 50_000;
    public static final int MAX_CHARS = 200_000;

    public DocumentExtractTool() {
        super("document_extract", new String[]{NaruToolTags.FILE_SYSTEM, NaruToolTags.SEMANTIC});
    }

    @Override
    public NText getDescription(NaruTask task) {
        return NText.ofPlain("Extract readable text from a local document: UTF-8 text/markdown/JSON, "
                + "HTML, PDF, DOCX, PPTX and XLSX. Output is bounded by max_chars.");
    }

    @Override
    public NaruToolDefinition getDefinition(NaruTask task) {
        return new NaruToolDefinitionFunction(name(), getDescription(task),
                NaruToolParameter.string("path", "Document path (absolute or relative to project/session dir)", true).build(),
                NaruToolParameter.integer("max_chars", "Maximum characters returned (default 50000, max 200000)", false).build());
    }

    @Override
    public String execute(NaruToolCallContext context) {
        String path = context.stringArg("path").orNull();
        if (NBlankable.isBlank(path)) return "ERROR: 'path' is required.";
        NPath p = context.task().resolve(path);
        NaruResource resource = NaruResource.of(NaruResourceType.FILE, p.toString());
        NaruAccessDecision access = NaruAccessGuard.check(context.task(), resource, NaruAction.READ);
        if (!access.allowed()) {
            return NaruAccessGuard.denyMessage(context.task(), resource, NaruAction.READ, access);
        }
        if (!p.exists()) return "ERROR: file not found: " + path;
        if (p.isDirectory()) return "ERROR: path is a directory: " + path;
        String text;
        try {
            text = DocumentTextExtractor.extract(p.toFile().get().toPath());
        } catch (Exception e) {
            return "ERROR: could not extract document: " + e.getMessage();
        }
        if (text == null || text.isBlank()) return "(no text extracted from " + p.name() + ")";
        int max = context.intArg("max_chars").orElse(DEFAULT_MAX_CHARS);
        max = Math.max(1, Math.min(MAX_CHARS, max));
        if (text.length() > max) {
            return text.substring(0, max) + "\n... [truncated " + (text.length() - max) + " chars]";
        }
        return text;
    }
}
