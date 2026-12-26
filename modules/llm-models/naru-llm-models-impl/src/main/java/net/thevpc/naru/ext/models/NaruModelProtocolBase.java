package net.thevpc.naru.ext.models;

import net.thevpc.naru.api.model.*;
import net.thevpc.naru.ext.models.cache.NaruModelCaching;
import net.thevpc.naru.ext.models.stream.NaruStreamResponseParser;
import net.thevpc.naru.ext.models.util.NaruModelUtils;
import net.thevpc.nuts.concurrent.NCallable;
import net.thevpc.nuts.concurrent.NRetryCall;
import net.thevpc.nuts.elem.*;
import net.thevpc.nuts.log.NLog;
import net.thevpc.nuts.net.*;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.mon.NChronometer;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.util.NLiteral;
import net.thevpc.nuts.util.NOptional;
import net.thevpc.nuts.util.NStringUtils;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NaruModelProtocolBase implements NaruModelProtocol {
    protected final NElementReader nElementReader;
    protected final NaruModelConfig model;
    protected final NaruModelCapabilities capabilities;
    protected final String configPrefix;
    protected final String chatPath;

    protected final NaruModelRequestSerializer serializer;
    protected final NaruModelProvider provider;

    /**
     * Whether the endpoint this protocol talks to is local. Decided by the
     * provider that built the protocol ({@link NaruModelProvider#isLocal}), so
     * the protocol never probes the host or parses a url itself.
     */
    protected final boolean local;

    /**
     * The read timeout the provider resolved for this model at construction,
     * used only when no explicit configuration says otherwise. Null keeps the
     * historical 120-second fallback for a protocol built outside a provider
     * factory (tests, direct construction).
     */
    protected final NDuration defaultReadTimeout;


    public NaruModelProtocolBase(NaruModelProvider provider, NaruModelConfig model, String configPrefix,
                                 String chatPath,
                                 NaruModelCapabilities capabilities,
                                 NaruModelRequestSerializer serializer,
                                 NElementDeserializer<NaruResponse> responseParser) {
        this(provider, model, configPrefix, chatPath, capabilities, serializer, responseParser, false, null);
    }

    public NaruModelProtocolBase(NaruModelProvider provider, NaruModelConfig model, String configPrefix,
                                 String chatPath,
                                 NaruModelCapabilities capabilities,
                                 NaruModelRequestSerializer serializer,
                                 NElementDeserializer<NaruResponse> responseParser,
                                 boolean local, NDuration defaultReadTimeout) {
        this.provider = provider;
        this.model = model;
        this.capabilities = capabilities;
        this.configPrefix = configPrefix;
        this.chatPath = prepareUrlPrefix(chatPath);
        this.nElementReader = NElementReader.ofJson();
        this.serializer = serializer;
        this.nElementReader.mapperStore().setDeserializer(NaruResponse.class, responseParser);
        this.local = local;
        this.defaultReadTimeout = defaultReadTimeout;
    }

    public NaruModelProvider provider() {
        return provider;
    }

    protected String apiKey(NaruModelContext context) {
        // design §6: the instance's own value (post $NAME) → layered env (session →
        // agent → system) under <instance id>.apiKey → the type's default env keys.
        // provider.apiKey() *is* that chain, and reading it first is the one ordering
        // change §6 requires: a registration's value must beat the env key of the
        // same name, not lose to it.
        String k = provider == null ? null
                : provider.apiKey(context).map(NStringUtils::stripToNull).orNull();
        if (k != null) {
            return k;
        }
        // legacy: a protocol built with a configPrefix that differs from the provider's
        // own name keeps resolving <configPrefix>.apiKey from env
        return configValue(context, "apiKey").orNull();
    }

    protected String apiKeyConfigKey() {
        return configPrefix + ".apiKey";
    }

    /**
     * Config resolution for any wire-layer key (design §6): the provider instance's
     * own value — {@code $NAME} references resolved per request against the layered
     * env (session → agent → system), so a rotated export needs no re-registration —
     * then that layered env under {@code <configPrefix>.<key>}. Empty when neither
     * is set (or a {@code $NAME} references an unset variable): an unresolved
     * reference is not a value, the caller falls through to its default.
     */
    protected NOptional<String> configValue(NaruModelContext context, String key) {
        if (provider != null) {
            String raw = provider.rawParam(key).orNull();
            if (!NBlankable.isBlank(raw)) {
                NOptional<String> resolved = NaruModelRegistration.interpolate(raw,
                        NaruModelRegistration.envResolver(context));
                if (resolved.isPresent() && !NBlankable.isBlank(resolved.get())) {
                    return NOptional.of(NStringUtils.strip(resolved.get()));
                }
            }
        }
        if (context != null) {
            String env = context.envValue(configPrefix + "." + key);
            if (!NBlankable.isBlank(env)) {
                return NOptional.of(env);
            }
        }
        return NOptional.ofEmpty();
    }

    private String prepareUrlPrefix(String urlPrefix) {
        if (NBlankable.isBlank(urlPrefix)) {
            return null;
        }
        while (urlPrefix.startsWith("/")) {
            urlPrefix = urlPrefix.substring(1).trim();
        }
        while (urlPrefix.endsWith("/")) {
            urlPrefix = urlPrefix.substring(0, urlPrefix.length() - 1).trim();
        }
        if (NBlankable.isBlank(urlPrefix)) {
            return null;
        }
        return urlPrefix.trim();
    }

    public static NaruToolCall parseXmlLikeToolCall(String input) {
        NaruToolCall c = new NaruToolCall();
        // Find the function name first
        Matcher funcMatcher = Pattern.compile("<function=([^>]+)>").matcher(input);
        if (funcMatcher.find()) {
            c.setName(funcMatcher.group(1));
        } else {
            return null;
        }

        // Find all parameters
        Matcher paramMatcher = Pattern.compile("<parameter=([^>]+)>(.*?)</parameter>", Pattern.DOTALL).matcher(input);
        while (paramMatcher.find()) {
            c.getArguments().put(paramMatcher.group(1), NElement.of(paramMatcher.group(2).trim()));
        }
        return c;
    }

    protected String url(NaruModelContext context, Map<String, NElement> env) {
        String url = configValue(context, "url").orElse("http://localhost:11434");
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /**
     * The endpoint to POST to, relative to the base url.
     *
     * <p>Overridable because some wire formats put the model in the path
     * ({@code models/gemini-2.5-pro:generateContent}) rather than in the body,
     * which a fixed path cannot express.
     */
    protected String chatPath(NaruModelContext context, Map<String, NElement> env) {
        return chatPath;
    }

    protected NDuration connectTimeout(NaruModelContext context, Map<String, NElement> env) {
        return configValue(context, "connectTimeout").flatMap(x -> NDuration.of(x))
                .orElseGetOptionalFrom(() -> NaruModelTimeouts.findScoped(context, model, "connectTimeout"))
                .orElseGetOptionalFrom(() -> configValue(context, "timeout").flatMap(x -> NDuration.of(x)))
                .orElseGetOptionalFrom(() -> NaruModelTimeouts.findScoped(context, model, "timeout"))
                .orElse(NDuration.ofSeconds(120));
    }

    /**
     * The read timeout for one call, in decreasing precedence:
     *
     * <ol>
     *   <li>the provider instance's own {@code readTimeout} ({@code --readTimeout}
     *       or {@code <id>.readTimeout}), then its {@code timeout};</li>
     *   <li>the scoped configuration — {@code model.<family>.readTimeout}, then
     *       {@code model.readTimeout}, then the same pair for {@code timeout} —
     *       resolved through the task/session/agent/settings chain;</li>
     *   <li>the hardware- and locality-aware default the provider resolved when it
     *       built this protocol ({@link NaruModelProvider#defaultReadTimeout}).</li>
     * </ol>
     *
     * <p>Host and GPU detection never happen here: the provider already asked, and
     * this protocol carries its answer.
     */
    protected NDuration readTimeout(NaruModelContext context, Map<String, NElement> env) {
        return configValue(context, "readTimeout").flatMap(x -> NDuration.of(x))
                .orElseGetOptionalFrom(() -> NaruModelTimeouts.findScoped(context, model, "readTimeout"))
                .orElseGetOptionalFrom(() -> configValue(context, "timeout").flatMap(x -> NDuration.of(x)))
                .orElseGetOptionalFrom(() -> NaruModelTimeouts.findScoped(context, model, "timeout"))
                .orElse(defaultReadTimeout == null ? NDuration.ofSeconds(120) : defaultReadTimeout);
    }

    protected NaruModelRequest preprocessRequest(NaruModelRequest mrequest, NaruModelContext context) {
        if (wrapsTools(mrequest) || emulatesToolCalls(mrequest)) {
            mrequest = NoToolWrapHelper.wrapRequest(mrequest,
                    NoToolWrapHelper.forToolCalls(mrequest.env()),
                    NoToolWrapHelper.forToolResults(mrequest.env()));
        }
        return applyThinking(mrequest, context);
    }

    /**
     * Whether the request's tools must be emulated because this model does not
     * speak the wire's native tool-call format: the model claims no tool
     * capability yet tools are offered. The explicit {@code emulate_tool_calls}
     * request-level override forces the same path for a model that <em>does</em>
     * claim the capability but is known not to honour it (a per-model
     * {@code .naru/models/*.md} front matter sets it).
     */
    protected boolean wrapsTools(NaruModelRequest mrequest) {
        return !capabilities.isTools() && !mrequest.tools().isEmpty();
    }

    protected boolean emulatesToolCalls(NaruModelRequest mrequest) {
        NElement e = mrequest.env() == null ? null : mrequest.env().get("emulate_tool_calls");
        return e != null && e.isBoolean() && Boolean.TRUE.equals(e.asBooleanValue().orNull());
    }

    /**
     * Publish an explicit {@code model.thinking} into the request env.
     *
     * <p>Here rather than in each protocol because the setting is provider-neutral
     * while its wire spelling is not: Ollama wants {@code think}, Anthropic-style
     * endpoints want a budget object, and most OpenAI-compatible servers want
     * nothing at all. Resolving it once means a protocol that has a spelling reads
     * one key instead of re-deriving the setting chain, and a protocol with no
     * spelling costs nothing.
     *
     * <p>Only an explicitly configured value is published. Absent stays absent, so a
     * protocol with no default of its own keeps its current behaviour instead of
     * inheriting an invented "off".
     */
    protected NaruModelRequest applyThinking(NaruModelRequest mrequest, NaruModelContext context) {
        NaruThinkingSetting.Stored stored = NaruThinkingConfig.findStored(context)
                .orElse(new NaruThinkingSetting.Stored(NaruThinkingSetting.DEFAULT, null));
        NaruThinkingCapability capability = capabilities == null
                ? NaruThinkingCapability.none() : capabilities.thinkingCapability();
        NaruThinkingResolution resolution = NaruThinkingResolver.resolveStored(
                stored.setting(), capability,
                NaruThinkingPolicy.from(context),
                NaruThinkingTuning.from(context));
        if (stored.warning() != null) {
            java.util.List<String> notes = new java.util.ArrayList<>(resolution.notes());
            notes.add(stored.warning());
            resolution = new NaruThinkingResolution(resolution.setting(), resolution.capability(),
                    resolution.policy(), resolution.request(), resolution.warnings(),
                    resolution.error(), notes);
        }
        NaruModelRequest request = mrequest.withThinkingResolution(resolution);
        NaruThinkingSupport.announceOnce(context, resolution);
        if (resolution.hasError()) {
            context.notice(NMsg.ofC("thinking: %s", resolution.error()).asWarning());
        }
        return request;
    }

    /**
     * Classifies a response status into "proceed" or "this attempt failed".
     *
     * <p>Shared by the batched and the streamed path so that a 401, a 429 and a
     * retryable 503 mean the same thing either way. Duplicating this is how a
     * streaming client ends up retrying a 400 forever, or ignoring a 429 that the
     * batched path honours.
     *
     * <p>On a 5xx {@code failFast} is called so a retry does not have to drain
     * an error page before reusing the connection.
     *
     * @param dynamicRetryAfter collects a server-sent {@code Retry-After} when
     *                          one is present, so the retry policy can honour it
     * @return {@code null} when the response should be read normally, otherwise
     *         the error body for the caller to log and report
     */
    protected String classifyStatus(NHttpResponse response, AtomicReference<NDuration> dynamicRetryAfter) {
        if (response.statusCode().equals(NHttpCode.TOO_MANY_REQUESTS)) {
            NDuration retryAfter = NaruModelUtils.parseRetryAfter(response);
            if (retryAfter != null) {
                dynamicRetryAfter.set(retryAfter);
            }
            return response.contentAsString();
        }
        if (response.isClientError()) {
            // Fatal 4xx error (e.g. 400, 401, 403, 404) -> Do not retry
            return response.contentAsString();
        }
        if (response.isError()) {
            // 5xx error -> retryable, honouring Retry-After when the server sent one
            NDuration retryAfter = NaruModelUtils.parseRetryAfter(response);
            if (retryAfter != null) {
                dynamicRetryAfter.set(retryAfter);
            }
            response.failFast();
            return response.contentAsString();
        }
        return null;
    }

    protected void prepareRequest(NHttpRequest request, NElement body, NaruModelContext context) {
        // Subclasses can inject headers, auth, etc.
    }

    /**
     * Format the request body once and refuse to send an empty one.
     *
     * <p>An empty body used to reach the server and be rejected with a bare
     * {@code 400 missing request body}, which told the user nothing about which
     * model or provider was at fault. Failing here names both instead.
     */
    private byte[] formatRequestBody(NElement body) {
        String json = NElementWriter.ofJson().formatPlain(body);
        if (NBlankable.isBlank(json) || "null".equals(json.trim())) {
            throw new NIllegalArgumentException(NMsg.ofC(
                    "empty request body while calling %s (model %s)",
                    provider().name(), model.model()));
        }
        return json.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * (Re-)arm the HTTP body just before an attempt.
     *
     * <p>{@code NHttpRequest} stores its body as a <em>single-read</em> input
     * source, so the first {@code run()} consumes it. Retrying the very same
     * request would therefore transmit an empty body -- exactly the state that
     * made Ollama answer {@code 400 missing request body}. The serialised bytes
     * are immutable, so re-applying them before every attempt rebuilds a fresh
     * single-read source and guarantees each attempt sends the identical
     * payload, which is also what prompt-cache correctness depends on.
     */
    private static void armRequestBody(NHttpRequest request, byte[] jsonBody) {
        request.requestBody(jsonBody);
        // NHttpRequest.header(...) appends rather than replaces: calling contentType on every
        // attempt (the initial arm plus each retry) sent duplicate Content-Type headers and
        // strict providers such as Mistral rejected the request with 422 / DeepSeek with 415.
        if (NBlankable.isBlank(request.contentType())) {
            request.contentType("application/json");
        }
    }

    /**
     * Serialise with the cache plan when the provider's serializer understands
     * one, and otherwise fall back to the plain three-argument call.
     *
     * <p>Degrading silently rather than throwing is deliberate: a provider can
     * declare caching support while reusing a shared serializer that predates
     * it, and a user should get uncached-but-working behaviour instead of an
     * error. {@code NaruCachePlanView.none()} keeps the emitted body identical
     * to what a non-segmented request always produced.
     */
    protected NElement serialize(NaruModelRequest request, NaruCachePlanView plan, NaruModelContext context) {
        return serialize(request, plan, context, false);
    }

    /**
     * Serialise, adding the streaming flag when the body is going to be read
     * incrementally.
     */
    protected NElement serialize(NaruModelRequest request, NaruCachePlanView plan, NaruModelContext context, boolean stream) {
        if (plan != null && plan.mode() != NaruCachingMode.NONE && serializer instanceof NaruCacheAwareRequestSerializer) {
            return ((NaruCacheAwareRequestSerializer) serializer).serialize(request, model,
                    context, plan, stream);
        }
        return serializer.serialize(request, model, context, stream);
    }

    protected void onResponseReceived(NHttpResponse response, NaruModelContext context) {
        // Subclasses can inspect headers, track telemetry, etc.
    }

    protected int maxRetries(NaruModelContext context, Map<String, NElement> env) {
        if (context != null) {
            NOptional<String> own = configValue(context, "maxRetries");
            if (own.isPresent()) {
                return NLiteral.of(own.get()).asInt().orElse(5);
            }
            String global = context.envValue("model.maxRetries");
            if (!NBlankable.isBlank(global)) {
                return NLiteral.of(global).asInt().orElse(5);
            }
        }
        return 5;
    }

    protected NDuration retryPeriod(NaruModelContext context, Map<String, NElement> env) {
        if (context != null) {
            NOptional<NDuration> own = configValue(context, "retryPeriod").flatMap(NDuration::of);
            if (own.isPresent()) {
                return own.get();
            }
            String global = context.envValue("model.retryPeriod");
            if (!NBlankable.isBlank(global)) {
                return NDuration.of(global).orElse(NDuration.ofSeconds(2));
            }
        }
        return NDuration.ofSeconds(2);
    }

    public static class NonRetryableWebException extends Error {
        private final String responseString;

        public NonRetryableWebException(Throwable cause, String responseString) {
            super(cause);
            this.responseString = responseString;
        }

        public String getResponseString() {
            return responseString;
        }
    }

    @Override
    public NaruResponse chat(NaruModelRequest mrequest, NaruModelContext context) {
        Map<String, NElement> env = mrequest.env();
        boolean toolsWrapped = wrapsTools(mrequest);
        boolean emulate_tool_calls = emulatesToolCalls(mrequest);

        NaruModelRequest preparedModelRequest = preprocessRequest(mrequest, context);

        // Plan the cache before serialising: the plan decides where breakpoints
        // land, so the serializer needs it. The body is built once and retried
        // verbatim, which is what we want — a retry must re-send the identical
        // prefix, not a freshly planned one that would invalidate itself.
        NaruCachingMode cachingMode = capabilities.cachingMode();
        NaruCachePlanView plannedCache;
        if (cachingMode != null && cachingMode != NaruCachingMode.NONE) {
            plannedCache = NaruModelCaching.plan(context, provider().name(), model.model(),
                    cachingMode, preparedModelRequest);
        } else {
            plannedCache = NaruCachePlanView.none();
        }
        final NaruCachePlanView cachePlan = prepareCacheState(preparedModelRequest, plannedCache,
                cachingMode, context, env, false);
        NElement body = serialize(preparedModelRequest, cachePlan, context);
        byte[] jsonBody = formatRequestBody(body);
        NHttpClient http = NHttpClient.of()
                .connectTimeout(connectTimeout(context, env))
                .baseUri(url(context, env));
        NHttpRequest request = http.POST(chatPath(context, env))
                .timeout(readTimeout(context, env));
        armRequestBody(request, jsonBody);
        prepareRequest(request, body, context);

        int maxRetries = maxRetries(context, env);
        NDuration baseDelay = retryPeriod(context, env);
        AtomicReference<NDuration> dynamicRetryAfter = new AtomicReference<>();
        AtomicInteger attemptCounter = new AtomicInteger(0);
        NElement headersElements = NElement.of(NaruModelUtils.maskedHeaders(request.headers()));
        try (NRetryCall<NaruResponse> retryCall = NRetryCall.of("llm-" + provider().name() + "-" + UUID.randomUUID(), new NaruProtocolChatWebCall(attemptCounter, request, body, jsonBody, dynamicRetryAfter, context, toolsWrapped, emulate_tool_calls, preparedModelRequest, cachePlan, cachingMode))) {
            retryCall.maxRetries(maxRetries)
                    .retryPeriod(attempt -> {
                        NDuration custom = dynamicRetryAfter.getAndSet(null);
                        if (custom != null && !custom.isZero()) {
                            return custom;
                        }
                        // Exponential backoff: baseDelay * 2^(attempt - 1)
                        return baseDelay.mul(Math.pow(2.0, Math.max(0, attempt - 1)));
                    });

            try {
                return retryCall.call();
            } catch (Exception e) {
                throw createAndLogWebError(request.effectiveUri(),headersElements,body,e);
            }
        }
    }

    private RuntimeException createAndLogWebError(String effectiveUri, NElement headersElements, NElement body, Throwable error){
        Throwable cause=error;
        String responseString=null;
        if(error instanceof NonRetryableWebException) {
            cause = error.getCause();
            responseString=((NonRetryableWebException)error).getResponseString();
        }
        NLog.of(getClass()).log(NMsg.ofC("Failed to communicate with %s at %s: %s\n-----HEADERS\n%s\n-----HEADERS\n-----BODY\n%s\n-----BODY%s",
                provider().name(), effectiveUri, cause.getMessage(),
                NElementWriter.ofTson().formatPlain(headersElements),
                NElementWriter.ofTson().formatPlain(body),
                responseString==null?"":
                        NMsg.ofC("\n-----RESPONSE\n%s\n-----RESPONSE",responseString)
        ).asError());
        return new NIllegalArgumentException(NMsg.ofC("Failed to communicate with %s at %s: %s", provider().name(), effectiveUri, cause.getMessage(), cause));
    }
    // ── Streaming ──────────────────────────────────────────────────────────────

    @Override
    public String providerName() {
        return provider == null ? null : provider.name();
    }

    /**
     * Runs a streamed call, retrying only while nothing has been delivered.
     *
     * <p>Retrying a stream that has already emitted tokens would deliver them
     * twice: the renderer has already drawn them and the transcript has already
     * recorded them, and there is no way to un-send bytes to a third party. So a
     * retry is allowed only while the attempt produced no chunk at all, which is
     * exactly the case a retry fixes -- a connection refused, a 503 before the
     * first token. Once anything has been delivered, the failure is reported.
     *
     * @param parser consumes events in order and assembles the response
     */
    /**
     * The path a streaming call posts to. Most wires use the same endpoint as a
     * batch call; a protocol whose stream has its own action or response mode
     * overrides this.
     */
    protected String streamChatPath(NaruModelContext context, Map<String, NElement> env) {
        return chatPath(context, env);
    }

    /**
     * Request preparation for a streaming call. Defaults to the batch hook so
     * authentication headers and the like are not repeated by every protocol.
     */
    protected void prepareStreamRequest(NHttpRequest request, NElement body, NaruModelContext context) {
        prepareRequest(request, body, context);
    }

    protected NaruResponse streamChat(NaruModelRequest mrequest, NaruModelContext context,
                                      NaruStreamResponseParser parser) {
        Map<String, NElement> env = mrequest.env();
        boolean toolsWrapped = wrapsTools(mrequest);
        boolean emulate_tool_calls = emulatesToolCalls(mrequest);
        NaruModelRequest preparedModelRequest = preprocessRequest(mrequest, context);

        NaruCachingMode cachingMode = capabilities.cachingMode();
        NaruCachePlanView plannedCache;
        if (cachingMode != null && cachingMode != NaruCachingMode.NONE) {
            plannedCache = NaruModelCaching.plan(context, provider().name(), model.model(),
                    cachingMode, preparedModelRequest);
        } else {
            plannedCache = NaruCachePlanView.none();
        }
        final NaruCachePlanView cachePlan = prepareCacheState(preparedModelRequest, plannedCache,
                cachingMode, context, env, true);
        // The body is built once and retried verbatim, exactly as in the batched
        // path: a retry must re-send the identical prefix, or it invalidates the
        // very cache state it is relying on.
        NElement body = serialize(preparedModelRequest, cachePlan, context, true);
        byte[] jsonBody = formatRequestBody(body);
        NHttpClient http = NHttpClient.of()
                .connectTimeout(connectTimeout(context, env))
                .baseUri(url(context, env));
        NHttpRequest request = http.POST(streamChatPath(context, env))
                .timeout(readTimeout(context, env))
                // Without this some servers buffer the whole event stream before
                // flushing, and "streaming" degrades into a slow batch call.
                .header("Accept", "text/event-stream")
                .header("Cache-Control", "no-cache");
        armRequestBody(request, jsonBody);
        prepareStreamRequest(request, body, context);

        int maxRetries = maxRetries(context, env);
        NDuration baseDelay = retryPeriod(context, env);
        AtomicReference<NDuration> dynamicRetryAfter = new AtomicReference<>();
        NElement headersElements = NElement.of(NaruModelUtils.maskedHeaders(request.headers()));
        int attempt = 0;
        for (; ; ) {
            attempt++;
            NHttpResponse response = null;
            Throwable error = null;
            try {
                NaruModelUtils.logWebRequest(request, NMsg.ofC("stream chat with %s (attempt %s)", model, attempt), body);
                armRequestBody(request, jsonBody);
                response = request.run();
                String errorBody = classifyStatus(response, dynamicRetryAfter);
                if (errorBody != null) {
                    if (response.isClientError()) {
                        throw new NonRetryableWebException(new NHttpResponseException(
                                NMsg.ofC("Client error (HTTP %s) from %s: %s", response.statusCode(),
                                        provider().name(), response.statusMessage()),
                                null, response.statusCode()), errorBody);
                    }
                    throw new NHttpResponseException(
                            NMsg.ofC("Server error (HTTP %s) from %s: %s", response.statusCode(),
                                    provider().name(), response.statusMessage()),
                            null, response.statusCode());
                }
                onResponseReceived(response, context);
                NaruResponse result = parser.read(response);
                if (toolsWrapped || emulate_tool_calls) {
                    // Same emulated-call extraction as the batched path: a wrapped
                    // request is answered inside the tag pair, and the streamed
                    // parser only ever assembled text, so the tags must be turned
                    // into calls here or the turn reads as a plain answer.
                    result = NoToolWrapHelper.unwrapResponse(result,
                            NoToolWrapHelper.forToolCalls(preparedModelRequest.env()), context);
                }
                commitCacheState(preparedModelRequest, cachePlan, cachingMode, context);
                return result;
            } catch (NonRetryableWebException nre) {
                throw createAndLogWebError(request.effectiveUri(),headersElements,body,nre);
            } catch (Exception e) {
                error = e;
                // Nothing delivered yet means the user saw nothing, so a retry is
                // invisible to them; anything delivered and the failure stands.
                if (!parser.hasDeliveredContent() && attempt <= maxRetries) {
                    NDuration wait = dynamicRetryAfter.getAndSet(null);
                    if (wait == null || wait.isZero()) {
                        wait = baseDelay.mul(Math.pow(2.0, Math.max(0, attempt - 1)));
                    }
                    NLog.of(getClass()).log(NMsg.ofC(
                            "Stream from %s failed before any output (attempt %s of %s): %s",
                            provider().name(), attempt, maxRetries, e.getMessage()));
                    try {
                        Thread.sleep(Math.max(0L, wait.toMillis()));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new NIllegalArgumentException(NMsg.ofC("Stream from %s was cancelled", provider().name()));
                    }
                    continue;
                }
                throw createAndLogWebError(request.effectiveUri(),headersElements,body,e);
            } finally {
                NaruModelUtils.logAudit(context,
                        provider().name(), model.model(), request, body, response,
                        null, error, attempt, NDuration.ofSeconds(0), java.time.Instant.now());
            }
        }
    }


    // ── Response parser ────────────────────────────────────────────────────────

    /**
     * Let a stateful-cache provider create, refresh or delete its provider-side
     * resource before the request body is serialised. The returned plan may carry
     * a {@link NaruCachePlanView#cachedResourceId()} and a prefix segment count so
     * the serializer omits the content the resource already holds.
     */
    protected NaruCachePlanView prepareCacheState(NaruModelRequest request, NaruCachePlanView plan,
                                                  NaruCachingMode mode, NaruModelContext context,
                                                  Map<String, NElement> env, boolean stream) {
        return plan;
    }

    /**
     * Remember the prefix this turn actually sent.
     *
     * <p>Overridable so a provider with a stateful cache can record the server's
     * resource id instead. Any failure here is swallowed: losing a cache hint
     * costs tokens, and must never cost the response the user is waiting for.
     */
    protected void commitCacheState(NaruModelRequest request, NaruCachePlanView plan,
                                    NaruCachingMode mode, NaruModelContext context) {
        if (mode == null || mode == NaruCachingMode.NONE || plan == null || context == null) {
            return;
        }
        try {
            NaruModelCaching.commit(context, provider().name(), model.model(), mode,
                    request.cacheableContext());
        } catch (RuntimeException ex) {
            NLog.of(getClass()).log(NMsg.ofC("Could not record prompt cache state: %s", ex.getMessage()));
        }
    }

    protected NaruResponse parseResponse(String json) {
        return nElementReader.read(json, NaruResponse.class);
    }


    @Override
    public NaruModelCapabilities getCapabilities() {
        return capabilities;
    }

    private class NaruProtocolChatWebCall implements NCallable<NaruResponse> {
        private final AtomicInteger attemptCounter;
        private final NHttpRequest request;
        private final NElement body;
        private final byte[] jsonBody;
        private final AtomicReference<NDuration> dynamicRetryAfter;
        private final NaruModelContext context;
        private final boolean toolsWrapped;
        private final boolean emulate_tool_calls;
        private final NaruModelRequest preparedModelRequest;
        private final NaruCachePlanView cachePlan;
        private final NaruCachingMode cachingMode;

        public NaruProtocolChatWebCall(AtomicInteger attemptCounter, NHttpRequest request, NElement body, byte[] jsonBody, AtomicReference<NDuration> dynamicRetryAfter, NaruModelContext context, boolean toolsWrapped, boolean emulate_tool_calls, NaruModelRequest preparedModelRequest, NaruCachePlanView cachePlan, NaruCachingMode cachingMode) {
            this.attemptCounter = attemptCounter;
            this.request = request;
            this.body = body;
            this.jsonBody = jsonBody;
            this.dynamicRetryAfter = dynamicRetryAfter;
            this.context = context;
            this.toolsWrapped = toolsWrapped;
            this.emulate_tool_calls = emulate_tool_calls;
            this.preparedModelRequest = preparedModelRequest;
            this.cachePlan = cachePlan;
            this.cachingMode = cachingMode;
        }

        @Override
        public NaruResponse call() {
            int attempt = attemptCounter.incrementAndGet();
            NChronometer chrono = NChronometer.of();
            java.time.Instant reqTime = java.time.Instant.now();
            NHttpResponse response = null;
            String responseString = null;
            Throwable error = null;
            try {
                NaruModelUtils.logWebRequest(request, NMsg.ofC("chat with %s (attempt %s)", model, attempt), body);
                armRequestBody(request, jsonBody);
                response = request.run();
                NHttpCode code = response.statusCode();

                String errorBody = NaruModelProtocolBase.this.classifyStatus(response, dynamicRetryAfter);
                if (errorBody != null) {
                    responseString = errorBody;
                    if (response.isClientError()) {
                        throw new NonRetryableWebException(new NHttpResponseException(
                                NMsg.ofC("Client error (HTTP %s) from %s: %s", code, NaruModelProtocolBase.this.provider().name(), response.statusMessage()),
                                null,
                                response.statusCode()
                        ), responseString);
                    }
                    // 429 or a retryable 5xx
                    throw new NHttpResponseException(
                            NMsg.ofC("%s from %s: %s",
                                    code.equals(NHttpCode.TOO_MANY_REQUESTS)
                                            ? "Rate limit exceeded (HTTP 429)"
                                            : "Server error (HTTP " + code + ")",
                                    NaruModelProtocolBase.this.provider().name(), response.statusMessage()),
                            null,
                            response.statusCode()
                    );
                }

                responseString = response.contentAsString();
                NaruModelProtocolBase.this.onResponseReceived(response, context);
                NElement responseElement = null;
                try {
                    responseElement = NElementReader.ofJson().read(responseString);
                } catch (Exception ignored) {
                }
                NaruModelUtils.logWebResponse(request, NMsg.ofC("chat with %s (attempt %s)", model, attempt), body, responseElement != null ? responseElement : responseString, chrono);
                NaruResponse naruResponse = NaruModelProtocolBase.this.parseResponse(responseString);
                if (toolsWrapped || emulate_tool_calls) {
                    naruResponse = NoToolWrapHelper.unwrapResponse(naruResponse,
                            NoToolWrapHelper.forToolCalls(preparedModelRequest.env()), context);
                }
                // Only now that the provider has accepted the request is the
                // prefix genuinely stored. Committing earlier — say, right after
                // serialising — would record a prefix that a failed call never
                // cached, and the next turn would trust a lie.
                NaruModelProtocolBase.this.commitCacheState(preparedModelRequest, cachePlan, cachingMode, context);
                return naruResponse;
            } catch (Throwable t) {
                error = t instanceof NonRetryableWebException ? t.getCause() : t;
                throw t;
            } finally {
                NaruModelUtils.logAudit(
                        context,
                        NaruModelProtocolBase.this.provider().name(),
                        model.model(),
                        request,
                        body,
                        response,
                        responseString,
                        error,
                        attempt,
                        chrono.duration(),
                        reqTime
                );
            }
        }
    }
}
