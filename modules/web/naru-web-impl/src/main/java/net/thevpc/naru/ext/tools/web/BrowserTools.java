package net.thevpc.naru.ext.tools.web;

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
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Browser automation tools backed by Chromium/CDP with a cookie-aware HTTP/DOM fallback. */
public final class BrowserTools {
    private BrowserTools() {
    }

    private abstract static class Base extends DefaultNaruTool {
        Base(String name, String description, String... extraTags) {
            super(name, tags(extraTags));
            this.description = description;
        }

        private static String[] tags(String... extraTags) {
            java.util.List<String> all = new java.util.ArrayList<>();
            all.add(NaruToolTags.NETWORK);
            if (extraTags != null) {
                for (String t : extraTags) {
                    if (t != null && !all.contains(t)) all.add(t);
                }
            }
            return all.toArray(new String[0]);
        }

        private final String description;

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain(description);
        }

        String run(NaruToolCallContext context, Action action) {
            try {
                return action.run(context.task());
            } catch (Exception e) {
                return "Error: " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }

        interface Action {
            String run(NaruTask task) throws Exception;
        }
    }

    public static final class NavigateTool extends Base {
        public NavigateTool() {
            super("browser_navigate", "Open a URL in the session browser and return a text/DOM snapshot with interactive elements. Uses headless Chromium when available, otherwise a static HTTP/DOM browser.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("url", "Absolute URL to open", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, task -> {
                String url = context.stringArg("url").orNull();
                if (NBlankable.isBlank(url)) return "Error: url is required";
                String denied = WebToolHelper.deny(task, url.trim());
                if (denied != null) return denied;
                return BrowserSessions.getOrCreate(task).navigate(url.trim());
            });
        }
    }

    public static final class SnapshotTool extends Base {
        public SnapshotTool() {
            super("browser_snapshot", "Return the current page title, URL, visible text and interactive element selectors from the session browser.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task));
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, task -> {
                BrowserSession s = BrowserSessions.getOrCreate(task);
                return s.snapshot();
            });
        }
    }

    public static final class ClickTool extends Base {
        public ClickTool() {
            super("browser_click", "Click a link or button in the session browser by CSS selector or visible text, then return the resulting snapshot.",
                    NaruToolTags.WRITE);
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("selector", "Optional CSS selector for the element to click", false).build(),
                    NaruToolParameter.string("text", "Optional visible text / aria-label of the element to click when selector is omitted", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, task -> {
                String selector = context.stringArg("selector").orNull();
                String text = context.stringArg("text").orNull();
                if (NBlankable.isBlank(selector) && NBlankable.isBlank(text)) {
                    return "Error: provide a selector or visible text to click.";
                }
                BrowserSession s = BrowserSessions.getOrCreate(task);
                return s.click(selector, text, url -> WebToolHelper.deny(task, url));
            });
        }
    }

    public static final class TypeTool extends Base {
        public TypeTool() {
            super("browser_type", "Type text into a form field or select an option by CSS selector, optionally submitting its form, then return the resulting snapshot.",
                    NaruToolTags.WRITE);
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("selector", "CSS selector of the input, textarea or select", true).build(),
                    NaruToolParameter.string("text", "Text to type or option to select", true).build(),
                    NaruToolParameter.bool("submit", "Submit the enclosing form after typing", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, task -> {
                String selector = context.stringArg("selector").orNull();
                String text = context.stringArg("text").orNull();
                if (NBlankable.isBlank(selector)) return "Error: selector is required";
                if (text == null) return "Error: text is required";
                boolean submit = context.booleanArg("submit").orElse(false);
                BrowserSession s = BrowserSessions.getOrCreate(task);
                return s.type(selector, text, submit, url -> WebToolHelper.deny(task, url));
            });
        }
    }

    public static final class ScreenshotTool extends Base {
        public ScreenshotTool() {
            super("browser_screenshot", "Capture a PNG screenshot of the current page in the session browser and save it to a file.",
                    NaruToolTags.WRITE);
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "Output PNG path (relative to the working directory unless absolute)", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, task -> {
                String pathArg = context.stringArg("path").orNull();
                if (NBlankable.isBlank(pathArg)) return "Error: path is required";
                NPath out = task.resolve(pathArg.trim());
                NaruResource resource = NaruResource.of(NaruResourceType.FILE, out.toString());
                NaruAccessDecision access = NaruAccessGuard.check(task, resource, NaruAction.WRITE);
                if (!access.allowed()) {
                    return NaruAccessGuard.denyMessage(task, resource, NaruAction.WRITE, access);
                }
                byte[] png = BrowserSessions.getOrCreate(task).screenshot();
                out.mkParentDirs();
                Path file = out.toFile().get().toPath();
                Files.write(file, png);
                return "Saved screenshot (" + png.length + " bytes) to " + out;
            });
        }
    }


    public static final class EvalTool extends Base {
        public EvalTool() {
            super("browser_eval", "Evaluate a JavaScript expression in the current page and return its value (requires the Chromium/CDP backend).",
                    NaruToolTags.WRITE);
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("expression", "JavaScript expression to evaluate in the current page", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, task -> {
                String expression = context.stringArg("expression").orNull();
                if (NBlankable.isBlank(expression)) return "Error: expression is required";
                return BrowserSessions.getOrCreate(task).evaluate(expression);
            });
        }
    }

    public static final class CloseTool extends Base {
        public CloseTool() {
            super("browser_close", "Close the session browser and release its resources.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task));
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, task -> {
                BrowserSessions.close(task.session());
                return "Browser closed.";
            });
        }
    }
}
