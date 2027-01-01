package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruConfigKey;
import net.thevpc.naru.api.registry.NaruConfigKeyProvider;

import java.util.List;

/**
 * The {@code naru.fs.*} caps the file tools read through {@code NaruTaskConfig}
 * (see {@link FileToolHelper}): every preview and listing limit a project can
 * raise or lower per task, session, agent or config file without touching code.
 * Declared here, next to the reads, so the settings surface offers exactly the
 * keys the tools understand.
 */
public class NaruFsConfigKeysProvider implements NaruConfigKeyProvider {

    @Override
    public String name() {
        return "fs";
    }

    @Override
    public List<NaruConfigKey> configKeys(NaruSession session) {
        return List.of(
                NaruConfigKey.of("naru.fs.read.previewChars",
                        "characters of a preview the file tools keep before truncating"),
                NaruConfigKey.of("naru.fs.read.maxLines",
                        "maximum lines a file read returns"),
                NaruConfigKey.of("naru.fs.read.lineNumbers",
                        "prefix every file-read line with its number").withValues("true", "false"),
                NaruConfigKey.of("naru.fs.find.contextLines",
                        "context lines printed around each name match"),
                NaruConfigKey.of("naru.fs.find.maxMatches",
                        "maximum matches a file/folder find reports"),
                NaruConfigKey.of("naru.fs.find.maxFiles",
                        "maximum files a file/folder find walks"),
                NaruConfigKey.of("naru.fs.grep.maxTotalMatches",
                        "maximum total matches grep reports"),
                NaruConfigKey.of("naru.fs.grep.maxOutputChars",
                        "characters of grep output kept before truncating"),
                NaruConfigKey.of("naru.fs.format.enabled",
                        "run the configured formatter after file writes and edits").withValues("true", "false"),
                NaruConfigKey.of("naru.fs.format.commands",
                        "formatter command or map of extension/glob to command; {file} is replaced with the file path"),
                NaruConfigKey.of("naru.fs.format.timeoutSeconds",
                        "seconds a formatter command may run after a file edit"),
                NaruConfigKey.of("naru.fs.format.auto",
                        "auto-detect an installed formatter when no explicit formatter command matches")
                        .withValues("true", "false"),
                NaruConfigKey.of("naru.fs.format.auto.path",
                        "extra executable search directories for formatter auto-detection (path-separator separated)"),
                NaruConfigKey.of("naru.fs.diagnostics.enabled",
                        "run the configured diagnostics command after a file edit and append its output")
                        .withValues("true", "false"),
                NaruConfigKey.of("naru.fs.diagnostics.commands",
                        "diagnostics command or map of extension/glob to command; output is fed back to the model"),
                NaruConfigKey.of("naru.fs.diagnostics.timeoutSeconds",
                        "seconds a diagnostics command may run after a file edit"),
                NaruConfigKey.of("naru.fs.lsp.enabled",
                        "run a configured LSP language server after file writes and append publishDiagnostics")
                        .withValues("true", "false"),
                NaruConfigKey.of("naru.fs.lsp.commands",
                        "LSP server command or map of extension/glob to command or {command,args,languageId,timeoutSeconds,initializationOptions}"),
                NaruConfigKey.of("naru.fs.lsp.servers",
                        "alias for naru.fs.lsp.commands"),
                NaruConfigKey.of("naru.fs.lsp.timeoutSeconds",
                        "seconds an LSP server may take to initialize and publish diagnostics after a file edit"),
                NaruConfigKey.of("naru.fs.lsp.auto",
                        "auto-detect an installed language server when no explicit LSP server is configured")
                        .withValues("true", "false"),
                NaruConfigKey.of("naru.fs.lsp.auto.path",
                        "extra executable search directories for LSP auto-detection (path-separator separated)")
        );
    }
}