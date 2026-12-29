package net.thevpc.naru.ext.tools.llm;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolTags;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;

/**
 * {@code image_generate} — generates one image with an OpenAI-compatible Images API
 * endpoint and saves it to a file in the workspace.
 *
 * <p>Configured through {@code naru.image.baseUrl}, {@code naru.image.apiKey},
 * {@code naru.image.model} and optional {@code naru.image.size}/{@code quality}.
 * The endpoint is checked against the session access policy before any socket is opened,
 * and writing the output file is checked as a normal file write.
 */
public class ImageGenerateTool extends DefaultNaruTool {

    public static final String BASE_URL_KEY = "naru.image.baseUrl";
    public static final String API_KEY_KEY = "naru.image.apiKey";
    public static final String MODEL_KEY = "naru.image.model";
    public static final String SIZE_KEY = "naru.image.size";
    public static final String QUALITY_KEY = "naru.image.quality";
    public static final String OUTPUT_DIR_KEY = "naru.image.outputDir";
    public static final String TIMEOUT_KEY = "naru.image.timeoutSeconds";

    public static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
    public static final String DEFAULT_MODEL = "gpt-image-1";
    public static final String DEFAULT_SIZE = "1024x1024";

    public ImageGenerateTool() {
        super("image_generate", new String[]{NaruToolTags.AI, NaruToolTags.NETWORK, NaruToolTags.WRITE});
    }

    @Override
    public NText getDescription(NaruTask task) {
        return NText.ofPlain("Generate an image from a text prompt using the configured image-generation endpoint "
                + "and save the resulting PNG/JPEG/WebP to a file. Returns the saved path.");
    }

    @Override
    public NaruToolDefinition getDefinition(NaruTask task) {
        return new NaruToolDefinitionFunction(name(), getDescription(task),
                NaruToolParameter.string("prompt", "Detailed text description of the image to generate", true).build(),
                NaruToolParameter.string("path", "Optional output file path; defaults to a generated filename in the working directory", false).build(),
                NaruToolParameter.string("model", "Optional image model override", false).build(),
                NaruToolParameter.string("size", "Optional image size such as 1024x1024, 1536x1024 or 1024x1536", false).build(),
                NaruToolParameter.string("quality", "Optional quality (low, medium, high, standard, hd)", false).build()
        );
    }

    @Override
    public String execute(NaruToolCallContext context) {
        return generate(context.task(),
                context.stringArg("prompt").orNull(),
                context.stringArg("path").orNull(),
                context.stringArg("model").orNull(),
                context.stringArg("size").orNull(),
                context.stringArg("quality").orNull());
    }

    static String generate(NaruTask task, String prompt, String pathArg, String modelArg,
                           String sizeArg, String qualityArg) {
        if (NBlankable.isBlank(prompt)) return "Error: prompt is required.";
        String base = NaruTaskConfig.getString(task, BASE_URL_KEY, DEFAULT_BASE_URL);
        if (NBlankable.isBlank(base)) base = DEFAULT_BASE_URL;
        String endpoint = endpoint(base.trim());
        String apiKey = firstNonBlank(
                NaruTaskConfig.getString(task, API_KEY_KEY, null),
                System.getenv("OPENAI_API_KEY"));
        if (NBlankable.isBlank(apiKey)) {
            return "Error: image generation requires " + API_KEY_KEY + " (or OPENAI_API_KEY).";
        }
        String model = firstNonBlank(modelArg, NaruTaskConfig.getString(task, MODEL_KEY, DEFAULT_MODEL));
        String size = firstNonBlank(sizeArg, NaruTaskConfig.getString(task, SIZE_KEY, DEFAULT_SIZE));
        String quality = firstNonBlank(qualityArg, NaruTaskConfig.getString(task, QUALITY_KEY, null));
        if (NBlankable.isBlank(model)) model = DEFAULT_MODEL;
        if (NBlankable.isBlank(size)) size = DEFAULT_SIZE;

        String denied = denyUrl(task, endpoint);
        if (denied != null) return denied;

        int timeout = NaruTaskConfig.getIntInRange(task, TIMEOUT_KEY, 120, 1, 600);
        var body = NElement.ofObjectBuilder()
                .set("model", model)
                .set("prompt", prompt)
                .set("n", 1)
                .set("size", size);
        if (!NBlankable.isBlank(quality)) body.set("quality", quality.trim());
        String json = NElementWriter.ofJson().formatPlain(body.build());
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(Math.min(timeout, 15)))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(timeout))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + apiKey.trim())
                    .header("User-Agent", "naru/1.2")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                String bodyText = response.body() == null ? "" : response.body();
                if (bodyText.length() > 1200) bodyText = bodyText.substring(0, 1200) + "…";
                return "Error: image generation failed with HTTP " + response.statusCode()
                        + (bodyText.isBlank() ? "" : ": " + bodyText);
            }
            NElement parsed = NElementReader.ofJson().read(response.body() == null ? "{}" : response.body());
            NObjectElement root = parsed.asObject().orNull();
            if (root == null) return "Error: image generation returned a non-object response.";
            NElement dataEl = root.get("data").orNull();
            NArrayElement data = dataEl == null ? null : dataEl.asArray().orNull();
            if (data == null || data.children().isEmpty()) {
                return "Error: image generation response contained no image data.";
            }
            NObjectElement first = data.children().get(0).asObject().orNull();
            if (first == null) return "Error: image generation response item was not an object.";
            byte[] bytes;
            String b64 = first.getStringValue("b64_json").orNull();
            if (!NBlankable.isBlank(b64)) {
                bytes = Base64.getDecoder().decode(b64.trim());
            } else {
                String url = first.getStringValue("url").orNull();
                if (NBlankable.isBlank(url)) {
                    return "Error: image generation response contained neither b64_json nor url.";
                }
                String urlDenied = denyUrl(task, url);
                if (urlDenied != null) return urlDenied;
                HttpRequest get = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(timeout))
                        .header("User-Agent", "naru/1.2")
                        .GET().build();
                HttpResponse<byte[]> imageResponse = client.send(get, HttpResponse.BodyHandlers.ofByteArray());
                if (imageResponse.statusCode() / 100 != 2) {
                    return "Error: downloading generated image failed with HTTP " + imageResponse.statusCode();
                }
                bytes = imageResponse.body();
            }
            if (bytes == null || bytes.length == 0) {
                return "Error: image generation produced an empty image.";
            }
            NPath out = outputPath(task, pathArg, model);
            NaruResource resource = NaruResource.of(NaruResourceType.FILE, out.toString());
            NaruAccessDecision access = NaruAccessGuard.check(task, resource, NaruAction.WRITE);
            if (!access.allowed()) {
                return NaruAccessGuard.denyMessage(task, resource, NaruAction.WRITE, access);
            }
            out.mkParentDirs();
            Files.write(out.toFile().get().toPath(), bytes);
            return "Generated image (" + bytes.length + " bytes) with " + model + " and saved it to " + out
                    + "\nUse it as an image attachment or pass the path to delegate_to_model for visual inspection.";
        } catch (Exception e) {
            return "Error generating image: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static NPath outputPath(NaruTask task, String pathArg, String model) {
        if (!NBlankable.isBlank(pathArg)) {
            NPath direct = task.resolve(pathArg.trim());
            if (extension(direct.name()) == null) direct = task.resolve(pathArg.trim() + ".png");
            return direct;
        }
        String dir = NaruTaskConfig.getString(task, OUTPUT_DIR_KEY, null);
        NPath base = NBlankable.isBlank(dir) ? task.workingDir() : task.resolve(dir.trim());
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
        String slug = model == null ? "image" : model.replaceAll("[^A-Za-z0-9._-]+", "-");
        return base.resolve("generated-" + slug + "-" + stamp + ".png");
    }

    private static String extension(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".png", ".jpg", ".jpeg", ".webp", ".gif"}) {
            if (n.endsWith(ext)) return ext;
        }
        return null;
    }

    private static String endpoint(String base) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        if (b.endsWith("/images/generations")) return b;
        if (b.endsWith("/images")) return b + "/generations";
        return b + "/images/generations";
    }

    private static String denyUrl(NaruTask task, String url) {
        NaruResource resource = NaruResource.url(url);
        NaruAccessDecision decision = NaruAccessGuard.check(task, resource, NaruAction.FETCH);
        return decision.allowed() ? null : NaruAccessGuard.denyMessage(task, resource, NaruAction.FETCH, decision);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!NBlankable.isBlank(v)) return v.trim();
        }
        return null;
    }
}
