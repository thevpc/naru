package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.registry.DefaultNaruToolset;
import net.thevpc.naru.api.registry.NaruTool;
import net.thevpc.naru.api.registry.NaruToolset;
import net.thevpc.naru.api.registry.NaruToolsetProvider;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.util.NNameFormat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class NaruFilesystemToolsetProvider implements NaruToolsetProvider {

    @Override
    public String name() {
        return "fs";
    }

    @Override
    public List<String> supportedTypes() {
        return Arrays.asList("fs");
    }


    @Override
    public NaruToolset createToolset(String id, NObjectElement config) {
        String type = NNameFormat.LOWER_KEBAB_CASE.format(id);
        switch (type) {
            case "fs":
                return new DefaultNaruToolset(id, fsTools());
            default:
                throw new NIllegalArgumentException(
                        NMsg.ofC(getClass().getSimpleName()+": unknown type '%s'", type)
                );
        }
    }

    private List<NaruTool> fsTools() {
        return Arrays.asList(
                new FileReadTool(), new FileWriteTool(), new FileAppendTool(),
                new FileEditLinesTool(), new FileEditSearchReplaceTool(), new FileCreateTool(),
                new FilePatchTool(),
                new FileGrepTool(), new DiffFilesTool(),
                new GetWorkingDirTool(), new FolderFindTool(), new SetWorkingDirTool(),
                new LspTools.HoverTool(), new LspTools.DefinitionTool(),
                new LspTools.ReferencesTool(), new LspTools.CompletionsTool(),
                new LspTools.CodeActionsTool(), new LspTools.ApplyCodeActionTool(),
                new LspTools.DiagnosticsTool()
        );
    }


    private List<NaruTool> allCommonTools() {
        List<NaruTool> all = new ArrayList<>();
        all.addAll(fsTools());
        return all;
    }
}