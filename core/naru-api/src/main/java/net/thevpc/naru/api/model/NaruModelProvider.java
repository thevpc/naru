package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.nuts.ext.NServiceLoader;
import net.thevpc.nuts.spi.NComponent;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.util.NLiteral;
import net.thevpc.nuts.util.NOptional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Abstraction over any LLM backend (Ollama, OpenAI, Anthropic, …).
 * Implement this interface to add a new provider.
 */
public interface NaruModelProvider extends NComponent {

    /**
     * Every provider discoverable on the current thread's classpath, in discovery order.
     * The shortest way for an embedding application to see what it can call.
     */
    static List<NaruModelProvider> all() {
        return all(null);
    }

    /** Every provider discoverable through {@code classLoader}, or the current one when null. */
    static List<NaruModelProvider> all(ClassLoader classLoader) {
        ClassLoader loader = classLoader == null
                ? Thread.currentThread().getContextClassLoader() : classLoader;
        return new ArrayList<>(NServiceLoader.of(NaruModelProvider.class, null, loader).loadAll(null));
    }

    /**
     * The protocol that talks to {@code model}. Implementations override this; the default only
     * serves a provider written against the deprecated session form.
     */
    default NOptional<NaruModelProtocol> getProtocol(NaruModelConfig model, NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "getProtocol", NaruModelConfig.class, NaruSession.class)) {
            return getProtocol(model, NaruModelLegacy.session(context));
        }
        throw NaruModelLegacy.missing(this, "getProtocol");
    }

    /**
     * @deprecated use {@link #getProtocol(NaruModelConfig, NaruModelContext)}
     */
    @Deprecated
    default NOptional<NaruModelProtocol> getProtocol(NaruModelConfig model, NaruSession session) {
        return getProtocol(model, NaruModelContext.of(session));
    }

    /**
     * Provider name for display purposes: the <b>instance id</b> this provider is
     * registered under ({@code gemini}, or {@code personal} for a registration of
     * the gemini type).
     */
    String name();

    /**
     * Provider-owned parameter declarations: knobs beyond the core registration vocabulary that
     * this provider type understands. Default empty, so every existing provider remains source- and
     * behaviour-compatible. The store, directive and desktop form read these declarations for
     * canonical keys, alias folding, secret handling, validation and completion.
     */
    default List<NaruModelParamDeclaration> paramDeclarations() {
        return List.of();
    }

    /**
     * The implementation type behind this instance: {@code gemini}, {@code ollama},
     * ... Defaults to {@link #name()} — a built-in provider is its own type — while
     * an instance created by {@link #newInstance(String)} keeps reporting the type
     * it was cloned from. Type-scoped behaviour (listing filters, lifecycle
     * commands, probe caching) reads this instead of {@link #name()}.
     */
    default String type() {
        return name();
    }

    /**
     * A new instance of the same implementation addressed as {@code id}. All its
     * configuration keys are scoped by {@link #name()} ({@code <id>.apiKey},
     * {@code <id>.url}, {@code <id>.timeout}, ...), so N instances of one type
     * never collide.
     *
     * <p>Default rejects: a provider that does not extend
     * {@link AbstractNaruModelProvider} (and therefore has no reusable
     * construction) cannot be instantiated this way.
     */
    default NaruModelProvider newInstance(String id) {
        throw new NIllegalArgumentException(NMsg.ofC("provider '%s' cannot be instantiated multiple times", name()));
    }

    default NOptional<String> apiKey(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "apiKey", NaruSession.class)) {
            return apiKey(NaruModelLegacy.session(context));
        }
        throw NaruModelLegacy.missing(this, "apiKey");
    }

    /**
     * The embedding protocol of this provider for {@code model}, or empty when the
     * provider/wire has no embeddings API. Separate from the chat protocol because
     * most wire formats expose a different endpoint and payload for vectors.
     */
    default NOptional<NaruEmbeddingProtocol> getEmbeddingProtocol(NaruModelConfig model, NaruModelContext context) {
        return NOptional.ofNamedEmpty("embeddings for " + (model == null ? null : model.model()));
    }

    /**
     * @deprecated use {@link #apiKey(NaruModelContext)}
     */
    @Deprecated
    default NOptional<String> apiKey(NaruSession session) {
        return apiKey(NaruModelContext.of(session));
    }

    /**
     * Fetch the list of available models from this provider.
     *
     * @return a list of model names
     */
    default List<String> findModelIds(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "findModelIds", NaruSession.class)) {
            return findModelIds(NaruModelLegacy.session(context));
        }
        throw NaruModelLegacy.missing(this, "findModelIds");
    }

    /**
     * @deprecated use {@link #findModelIds(NaruModelContext)}
     */
    @Deprecated
    default List<String> findModelIds(NaruSession session) {
        return findModelIds(NaruModelContext.of(session));
    }

    /**
     * Capabilities already discovered for this model, without touching the
     * network. Used by the single thinking-capability lookup so a model switch can
     * resolve from cache immediately. Default: nothing cached.
     */
    default NOptional<NaruModelCapabilities> cachedCapabilities(String model, NaruModelContext context) {
        return NOptional.ofNamedEmpty("cached capabilities for " + model);
    }

    /**
     * Optional provider-supplied catalog metadata beyond capabilities.
     */
    default NaruModelInfo getModelInfo(String model, NaruModelCapabilities capabilities, NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "getModelInfo", String.class, NaruModelCapabilities.class, NaruSession.class)) {
            return getModelInfo(model, capabilities, NaruModelLegacy.session(context));
        }
        return new NaruModelInfo(name(), model, capabilities);
    }

    /**
     * @deprecated use {@link #getModelInfo(String, NaruModelCapabilities, NaruModelContext)}
     */
    @Deprecated
    default NaruModelInfo getModelInfo(String model, NaruModelCapabilities capabilities, NaruSession session) {
        return getModelInfo(model, capabilities, NaruModelContext.of(session));
    }

    /**
     * Whether this provider is currently reachable/usable.
     * Used to hide unavailable providers from model listings
     * (e.g. {@code /model list} should not display a local server that is down).
     *
     * <p>Default is {@code true} (assume available). Providers backed by a
     * remote/local HTTP server may override this to probe reachability.
     */
    default boolean isAvailable(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "isAvailable", NaruSession.class)) {
            return isAvailable(NaruModelLegacy.session(context));
        }
        return true;
    }

    /**
     * @deprecated use {@link #isAvailable(NaruModelContext)}
     */
    @Deprecated
    default boolean isAvailable(NaruSession session) {
        return isAvailable(NaruModelContext.of(session));
    }

    /**
     * A short, user-facing explanation of why this provider currently lists no model —
     * {@code "API key not set"}, {@code "endpoint unreachable"}, and so on — or {@code null}
     * when there is nothing to explain.
     *
     * <p>The catalog omits a provider whose listing is empty, which is correct but silent: a host
     * that shows the catalog (the desktop model picker, {@code /model list}) can call this to tell
     * the user <em>why</em> a provider they expect is missing instead of leaving them guessing
     * between "no key", "disabled" and "not registered at all".
     */
    default String statusMessage(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "statusMessage", NaruSession.class)) {
            return statusMessage(NaruModelLegacy.session(context));
        }
        return null;
    }

    /**
     * @deprecated use {@link #statusMessage(NaruModelContext)}
     */
    @Deprecated
    default String statusMessage(NaruSession session) {
        return statusMessage(NaruModelContext.of(session));
    }

    /**
     * Whether this provider's endpoint runs on the local machine (a local Ollama,
     * llama.cpp or endpoint, as opposed to a cloud API). Local endpoints get a much
     * longer default read timeout, because prefill on constrained hardware is slow,
     * not broken.
     *
     * <p>The decision is a property of the endpoint, not of the protocol: a
     * registration with {@code --local=true} forces it, otherwise a provider that
     * talks to a configured {@code --url} derives it from that url
     * (localhost/127.0.0.1/[::1]). Defaults to {@code false} (remote).
     */
    default boolean isLocal(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "isLocal", NaruSession.class)) {
            return isLocal(NaruModelLegacy.session(context));
        }
        return false;
    }

    /**
     * @deprecated use {@link #isLocal(NaruModelContext)}
     */
    @Deprecated
    default boolean isLocal(NaruSession session) {
        return isLocal(NaruModelContext.of(session));
    }

    /**
     * Whether a dedicated GPU is available for a local endpoint, used to pick
     * between the CPU and GPU default timeouts. Defaults to platform detection;
     * overridable so a provider (or a test) can decide differently.
     */
    default boolean hasDedicatedGpu() {
        return NaruModelTimeouts.hasDedicatedGpu();
    }

    /**
     * The default read timeout this provider resolves for a model at construction
     * time, before any explicit configuration is consulted.
     *
     * <p>The provider is the factory of the protocol, so it is the one place that
     * knows both locality ({@link #isLocal(NaruModelContext)}) and hardware
     * ({@link #hasDedicatedGpu()}). The protocol receives this value and never
     * probes the host itself. An explicit {@code readTimeout}/{@code timeout} still
     * wins over it.
     */
    default NDuration defaultReadTimeout(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "defaultReadTimeout", NaruSession.class)) {
            return defaultReadTimeout(NaruModelLegacy.session(context));
        }
        return NaruModelTimeouts.defaultReadTimeout(isLocal(context), hasDedicatedGpu());
    }

    /**
     * @deprecated use {@link #defaultReadTimeout(NaruModelContext)}
     */
    @Deprecated
    default NDuration defaultReadTimeout(NaruSession session) {
        return defaultReadTimeout(NaruModelContext.of(session));
    }

    void setParam(String name, String value);

    NOptional<String> getParam(String name);

    /**
     * The parameter's stored value, never masked — the config resolution path
     * (design doc §6: the wire layer reads {@code url}, {@code apiKey}, ... from
     * the instance's own params first) must see the real credential, while
     * listings go through {@link #getParam(String)} and may show a mask.
     */
    default NOptional<String> rawParam(String name) {
        return getParam(name);
    }

    Set<String> getParamNames();

    /**
     * The wire protocol id this provider speaks natively: what a registration
     * gets when it passes no {@code --protocol}, and the shape a
     * {@code --protocol=<wire>} equal to it accepts idempotently (design doc §8).
     * Defaults to {@code "openai"} (the OpenAI-compatible request shape).
     */
    default String defaultProtocol() {
        return "openai";
    }

    /**
     * The wire protocol ids this provider can honour for {@code --protocol=<wire>}
     * (design doc §8): the type's own {@link #defaultProtocol()} plus any override
     * shapes it knows ({@code openai}, {@code anthropic}, {@code gemini}, ...).
     * The ids are the ones the provider's protocol factory
     * ({@code createProtocol} on the OpenAI-compatible base) resolves against.
     *
     * <p>Defaults to the type's {@link #defaultProtocol()} — naming the default
     * wire explicitly is then a no-op. A provider whose wire shape is genuinely
     * fixed and unnameable overrides with an empty set, so
     * {@code /model add --protocol=} rejects the flag instead of silently
     * ignoring it.
     */
    default Set<String> supportedProtocols() {
        return Set.of(defaultProtocol());
    }

    boolean isEnabled();

    void setEnabled(boolean enabled);

    default boolean isSupportedInstallModel() {
        return false;
    }

    default void installModel(NaruModelKey key, NaruSession session) {
        throw new NIllegalArgumentException(NMsg.ofC("not supported install for %s", NLiteral.of(name())));
    }

    default boolean isSupportedUninstallModel() {
        return false;
    }

    default void uninstallModel(NaruModelKey key, NaruSession session) {
        throw new NIllegalArgumentException(NMsg.ofC("not supported uninstall for %s", NLiteral.of(name())));
    }

    default boolean isSupportedUnloadModel() {
        return false;
    }

    /**
     * Unloads a model using the context API (the standalone-callable form).
     * Implementations should override this; the legacy {@link NaruSession} form
     * delegates here so callers outside a workspace can release VRAM too.
     */
    default void unloadModel(NaruModelKey key, NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "unloadModel", NaruModelKey.class, NaruSession.class)) {
            unloadModel(key, NaruModelLegacy.session(context));
            return;
        }
        throw new NIllegalArgumentException(NMsg.ofC("not supported unload for %s", NLiteral.of(name())));
    }

    /** @deprecated use {@link #unloadModel(NaruModelKey, NaruModelContext)} */
    @Deprecated
    default void unloadModel(NaruModelKey key, NaruSession session) {
        unloadModel(key, NaruModelContext.of(session));
    }

    default boolean isSupportedPsModel() {
        return false;
    }

    /** Currently resident models, using the context API (standalone-callable). */
    default List<NaruModelPsResult> psModel(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "psModel", NaruSession.class)) {
            return psModel(NaruModelLegacy.session(context));
        }
        throw new NIllegalArgumentException(NMsg.ofC("not supported ps for %s", NLiteral.of(name())));
    }

    /** @deprecated use {@link #psModel(NaruModelContext)} */
    @Deprecated
    default List<NaruModelPsResult> psModel(NaruSession session) {
        return psModel(NaruModelContext.of(session));
    }
}
