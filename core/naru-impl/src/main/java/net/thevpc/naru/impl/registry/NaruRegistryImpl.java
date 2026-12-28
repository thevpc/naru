package net.thevpc.naru.impl.registry;

import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.access.*;
import net.thevpc.naru.api.context.NaruContextCompactor;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.mode.NaruPromptMode;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.api.registry.*;
import net.thevpc.naru.impl.config.NaruCoreConfigKeyProvider;
import net.thevpc.naru.impl.engine.NaruSessionImpl;
import net.thevpc.naru.impl.ia.mode.NaruModeRegistry;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NPairElement;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.ext.NServiceLoader;
import net.thevpc.nuts.reflect.NClassLoader;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Registry of all tools available to the agent.
 *
 * <p>Tools are kept in insertion order so the model always sees them in a
 * deterministic sequence.
 */
public class NaruRegistryImpl implements NaruRegistry {

    private final Map<String, NaruToolsetProvider> toolsetProviders = new LinkedHashMap<>();
    private final Map<String, NaruDirectiveProvider> directiveProviders = new LinkedHashMap<>();
    private final Map<String, NaruToolTagProvider> toolTagProviders = new LinkedHashMap<>();
    private final List<NaruToolset> activeToolsets = new ArrayList<>();
    private final Set<NaruToolset> openedToolsets = Collections.newSetFromMap(new IdentityHashMap<>());
    //    private final Map<String, NaruTool> tools = new LinkedHashMap<>();
    private final Map<String, NaruDirective> availableDirectives = new LinkedHashMap<>();
    private final Map<String, NaruToolTag> availableToolTags = new LinkedHashMap<>();
    private final Map<String, String> directiveAliases = new LinkedHashMap<>();
    private final Map<String, NaruModelProvider> modelProviders = new HashMap<>();
    private final ConcurrentHashMap<String, Map<String, NaruModelDiscoveryIssue>> modelDiscoveryIssues =
            new ConcurrentHashMap<>();
    private final List<NaruSessionExtension> sessionExtensions = new ArrayList<>();
    private final List<NaruContextCompactor> compactors = new ArrayList<>();
    private final Map<String, NaruConfigKeyProvider> configKeyProviders = new LinkedHashMap<>();
    private final NaruModeRegistry modeRegistry = new NaruModeRegistry();
    private final NaruSession session;
    private final Predicate<NaruDirective> directiveFilter;
    private final Predicate<NaruTool> toolFilter;
    private final Predicate<NaruToolTag> tagFilter;
    private final NaruModelFilter modelFilter;
    private final NClassLoader classLoader;

//    public NaruRegistryImpl(NaruSession session
//            , Predicate<NaruDirective> directiveFilter
//            , Predicate<NaruTool> toolFilter
//            , Predicate<NaruToolTag> tagFilter
//    ) {
//        this(session, directiveFilter, toolFilter, tagFilter, null);
//    }

    public NaruRegistryImpl(NaruSession session
            , Predicate<NaruDirective> directiveFilter
            , Predicate<NaruTool> toolFilter
            , Predicate<NaruToolTag> tagFilter
            , NaruModelFilter modelFilter,
                            NClassLoader classLoader
    ) {
        this.session = session;
        this.directiveFilter = directiveFilter;
        this.toolFilter = toolFilter;
        this.tagFilter = tagFilter;
        this.modelFilter = modelFilter;
        this.classLoader = classLoader;
    }

    @Override
    public NaruModelFilter modelFilter() {
        return modelFilter;
    }

    @Override
    public List<NaruPromptMode> modes() {
        return modeRegistry.modes();
    }

    @Override
    public List<String> modeNames() {
        return modes().stream().map(x -> NNameFormat.LOWER_KEBAB_CASE.format(x.name())).collect(Collectors.toList());
    }

    @Override
    public List<String> modeNamesAndAliases() {
        List<String> all = new ArrayList<>();
        for (NaruPromptMode mode : modes()) {
            all.add(NNameFormat.LOWER_KEBAB_CASE.format(mode.name()));
            for (String alias : mode.aliases()) {
                all.add(NNameFormat.LOWER_KEBAB_CASE.format(alias));
            }
        }
        return all;
    }

    @Override
    public void declareMode(NaruPromptMode mode) {
        modeRegistry.register(mode);
    }

    @Override
    public NOptional<NaruPromptMode> mode(String mode) {
        return modeRegistry.mode(mode);
    }


    @Override
    public NaruRegistry registerDirectiveProvider(NaruDirectiveProvider directiveProvider) {
        if (directiveProviders.containsKey(directiveProvider.name())) {
            throw new IllegalArgumentException("directive provider " + directiveProvider.name() + " already registered");
        }
        directiveProviders.put(directiveProvider.name(), directiveProvider);
        for (NaruDirective directive : directiveProvider.directives()) {
            registerDirective(directive);
        }
        return this;
    }

    @Override
    public NaruRegistry registerToolTagProvider(NaruToolTagProvider toolTagProvider) {
        String n = NNameFormat.LOWER_KEBAB_CASE.format(toolTagProvider.name());
        if (toolTagProviders.containsKey(n)) {
            throw new IllegalArgumentException("tool tag provider " + n + " already registered");
        }
        toolTagProviders.put(n, toolTagProvider);
        for (NaruToolTag directive : toolTagProvider.tags()) {
            registerToolTag(directive);
        }
        return this;
    }


    @Override
    public NaruRegistry registerToolsetProvider(NaruToolsetProvider tool) {
        toolsetProviders.put(tool.name(), tool);
        NObjectElement e = session.agent().env().get("toolset." + tool.name()).map(x -> {
            if (x instanceof NObjectElement) {
                return (NObjectElement) x;
            }
            return NObjectElement.ofEmpty();
        }).orElse(NObjectElement.ofEmpty());
        List<NPairElement> pairs = e.namedPairs();
        for (NPairElement p : pairs) {
            NObjectElement config = p.value().asObject().orElse(NObjectElement.ofEmpty());
            String id = p.key().asStringValue().orNull();
            if (tool.accept(id, config)) {
                registerToolset(tool.createToolset(id, config));
            }
        }
        if (pairs.isEmpty()) {
            for (String t : tool.supportedTypes()) {
                NObjectElement config = e.get(t).map(x -> x.asObject().orElse(NObjectElement.ofEmpty())).orElse(NObjectElement.ofEmpty());
                if (tool.accept(t, config)) {
                    registerToolset(tool.createToolset(t, config));
                }
            }
        }
        return this;
    }

    public NaruRegistry registerToolset(NaruToolset toolset) {
        activeToolsets.add(toolset);
        if (session.isRunning()) {
            openToolset(toolset);
        }
        return this;
    }

    private void openToolset(NaruToolset toolset) {
        if (openedToolsets.add(toolset)) {
            try {
                toolset.open(session);
            } catch (RuntimeException | Error ex) {
                openedToolsets.remove(toolset);
                try {
                    toolset.close();
                } catch (Exception closeError) {
                    ex.addSuppressed(closeError);
                }
                throw ex;
            }
        }
    }

    public NOptional<NaruTool> findTool(String name) {
        ensureLazyToolsetsOpen();
        for (NaruToolset a : activeToolsets) {
            for (NaruTool tool : a.tools()) {
                if (toolFilter == null || toolFilter.test(tool)) {
                    if (tool.name().equals(name)) {
                        return NOptional.of(tool);
                    }
                }
            }
        }
        return NOptional.ofNamedEmpty(NMsg.ofC("tool '%s'", name));
    }

    public Map<String, NaruTool> tools() {
        ensureLazyToolsetsOpen();
        Map<String, NaruTool> all = new LinkedHashMap<>();
        for (NaruToolset a : activeToolsets) {
            for (NaruTool tool : a.tools()) {
                if (toolFilter == null || toolFilter.test(tool)) {
                    all.put(tool.name(), tool);
                }
            }
        }
        return all;
    }

    @Override
    public List<NaruToolset> toolsets() {
        return List.copyOf(activeToolsets);
    }

    /**
     * Opens every toolset not opened yet. A toolset that fails to open is closed again, and so
     * is everything opened before it, so a session that cannot start holds no live resources.
     */
    @Override
    public void openToolsets() {
        try {
            for (NaruToolset toolset : activeToolsets) {
                openToolset(toolset);
            }
        } catch (RuntimeException | Error ex) {
            closeToolsets();
            throw ex;
        }
    }

    /**
     * Closes the toolsets this registry opened, and only those: a toolset that was never opened
     * has nothing to release. A failing close is reported rather than swallowed.
     */
    /**
     * Opens restartable toolsets skipped during a resumed start on first tool lookup. A toolset
     * that is already open, pinned, or not yet started is untouched.
     */
    private void ensureLazyToolsetsOpen() {
        if (session == null || !session.isRunning()) return;
        for (NaruToolset toolset : activeToolsets) {
            if (!openedToolsets.contains(toolset)) {
                openToolset(toolset);
            }
        }
    }

    /**
     * Reopens pinned toolsets on wake. Restartable toolsets are left for
     * {@link #ensureLazyToolsetsOpen()} so an idle activation does not pay for every remote MCP
     * server it may never call.
     */
    @Override
    public void resumeToolsets() {
        try {
            for (NaruToolset toolset : activeToolsets) {
                if (toolset.hibernationPolicy() == net.thevpc.naru.api.registry.NaruHibernationPolicy.RESTARTABLE) {
                    continue;
                }
                openToolset(toolset);
            }
        } catch (RuntimeException | Error ex) {
            closeToolsets();
            throw ex;
        }
    }

    @Override
    public void closeToolsets() {
        for (NaruToolset toolset : activeToolsets) {
            if (openedToolsets.remove(toolset)) {
                try {
                    toolset.close();
                } catch (Exception ex) {
                    session.log(NaruLogMode.SCRIPT, NMsg.ofC(
                            "toolset '%s' failed to close: %s", toolset.id(), ex.getMessage()).asError());
                }
            }
        }
    }

    public Map<String, NaruDirective> directives() {
        return availableDirectives;
    }


    @Override
    public NaruRegistry registerDirective(NaruDirective directive) {
        if (directive == null) {
            return this;
        }
        if (directiveFilter != null) {
            if (!directiveFilter.test(directive)) {
                return this;
            }
        }
        availableDirectives.put(directive.name(), directive);
        for (String alias : directive.getAliases()) {
            String old = directiveAliases.get(alias);
            if (old != null && !old.equals(directive.name())) {
                throw new IllegalArgumentException("alias " + alias + " is already used by " + old);
            }
            directiveAliases.put(alias, directive.name());
        }
        return this;
    }

    private NaruRegistry registerToolTag(NaruToolTag tool) {
        if (tagFilter != null) {
            if (!tagFilter.test(tool)) {
                return this;
            }
        }
        String n = NNameFormat.LOWER_KEBAB_CASE.format(tool.name());
        if (!availableToolTags.containsKey(n)) {
            availableToolTags.put(n, tool);
        } else {
            //just ignore?
        }
        return this;
    }

    @Override
    public NaruRegistry registerModelProvider(NaruModelProvider provider) {
        modelProviders.put(NStringUtils.strip(provider.name()).toLowerCase(), provider);
        return this;
    }

    @Override
    public NaruRegistry registerConfigKeyProvider(NaruConfigKeyProvider configKeyProvider) {
        String n = configKeyProvider.name();
        if (configKeyProviders.containsKey(n)) {
            throw new IllegalArgumentException("config key provider " + n + " already registered");
        }
        configKeyProviders.put(n, configKeyProvider);
        return this;
    }

    /**
     * Every key the registered providers declare for this session, sorted by key.
     *
     * <p>Aggregated on demand because the surface is per-session (dynamic keys
     * such as {@code model.qwen.readTimeout} follow what the session knows).
     * Duplicate keys keep the first declaration, which is the one the {@code /settings}
     * listing shows; a provider that throws is skipped so a broken extension may not
     * break completion.
     */
    @Override
    public List<NaruConfigKey> configKeys() {
        TreeMap<String, NaruConfigKey> byKey = new TreeMap<>();
        for (NaruConfigKeyProvider provider : configKeyProviders.values()) {
            try {
                List<NaruConfigKey> keys = provider.configKeys(session);
                if (keys != null) {
                    for (NaruConfigKey key : keys) {
                        if (key != null && !byKey.containsKey(key.key())) {
                            byKey.put(key.key(), key);
                        }
                    }
                }
            } catch (RuntimeException e) {
                session.log(NaruLogMode.DEBUG, NMsg.ofC(
                        "config-key provider '%s' failed: %s", provider.name(), e.getMessage()));
            }
        }
        return new ArrayList<>(byKey.values());
    }

    public Map<String, NaruModelProvider> modelProviders() {
        return modelProviders;
    }

    @Override
    public List<NaruModelInfo> modelsInfos(NaruSession session) {
        ArrayList<NaruModelInfo> a = new ArrayList<>();
        // iterate modelsKeys() so that the (provider,model) order is *identical* to the
        // one used to resolve positional indexes. Any drift here silently maps
        // '/model use <n>' to a different model than the one displayed at position <n>.
        for (NaruModelKey k : modelsKeys(session)) {
            NaruModelProvider p = modelProviders.get(k.provider().toLowerCase());
            if (p == null) {
                continue;
            }
            a.add(describe(p, k, session));
        }
        return a;
    }

    /**
     * The catalog row for one key, or a capability-less row when the provider cannot
     * describe it.
     *
     * <p>Capabilities are listing metadata, so losing them costs one row; letting the throw
     * escape costs the whole catalog and desynchronises the displayed order from the
     * positional indexes the host just printed. It is not necessarily a provider fault
     * either: a host that mixes live {@code nuts-api} classes with a cached {@code nuts-runtime}
     * jar reaches this through an {@link AbstractMethodError}, which is an {@code Error} and
     * so walks straight past a {@code catch (RuntimeException)}.
     */
    private NaruModelInfo describe(NaruModelProvider p, NaruModelKey k, NaruSession session) {
        try {
            NaruModelContext context = NaruModelContext.of(session);
            NaruModelProtocol protocol = p.getProtocol(new NaruModelConfig(p.name(), k.model()), context).orNull();
            return p.getModelInfo(k.model(), protocol == null ? null : protocol.getCapabilities(), context);
        } catch (Throwable t) {
            session.log(NaruLogMode.DEBUG, NMsg.ofC("could not describe %s : %s", k, t));
            return new NaruModelInfo(k.provider(), k.model(), null);
        }
    }

    @Override
    public List<NaruModelKey> modelsKeys(NaruSession session) {
        // LinkedHashSet: a provider may report the same (provider,model) twice (e.g. a
        // custom endpoint whose id collides with a cloud provider). Duplicates would make
        // positional indexes ambiguous, so only the first occurrence is kept.
        Set<NaruModelKey> set = new LinkedHashSet<>();
        Map<String, NaruModelDiscoveryIssue> issues = new LinkedHashMap<>();
        for (NaruModelProvider p : modelProviders.values()) {
            String providerName = p.name();
            NaruModelContext context = NaruModelContext.of(session);
            boolean available;
            try {
                available = p.isAvailable(context);
            } catch (RuntimeException e) {
                // a single broken provider must not break listing for all the others, but
                // the failure is still worth reporting to the user
                issues.put(providerName, new NaruModelDiscoveryIssue(providerName,
                        NaruModelDiscoveryIssue.Kind.FAILED,
                        "availability probe failed: " + describeError(e)));
                continue;
            }
            if (!available) {
                String why = statusMessage(p, context);
                issues.put(providerName, new NaruModelDiscoveryIssue(providerName,
                        NaruModelDiscoveryIssue.Kind.UNAVAILABLE,
                        why == null ? "provider unavailable (endpoint unreachable or not ready)" : why));
                continue;
            }
            if (!p.isEnabled()) {
                // enabled=false hides an instance from every listing and from index
                // resolution: a registration switched off selects nothing at all
                issues.put(providerName, new NaruModelDiscoveryIssue(providerName,
                        NaruModelDiscoveryIssue.Kind.DISABLED,
                        "disabled (enabled=false)"));
                continue;
            }
            List<String> ids;
            try {
                ids = p.findModelIds(context);
            } catch (RuntimeException e) {
                // a single unreachable provider must not break listing for all the others
                issues.put(providerName, new NaruModelDiscoveryIssue(providerName,
                        NaruModelDiscoveryIssue.Kind.FAILED,
                        "model discovery failed: " + describeError(e)));
                ids = Collections.emptyList();
            }
            if (ids == null) {
                ids = Collections.emptyList();
            }
            Set<String> declared = declaredModels(p);
            if (declared != null) {
                // design §7: --model=/--models= pins the instance to a declared subset;
                // whatever the type enumerates outside of it is not selectable under
                // this instance id
                List<String> filtered = ids.stream().filter(declared::contains).collect(Collectors.toList());
                if (filtered.isEmpty() && !ids.isEmpty()) {
                    issues.put(providerName, new NaruModelDiscoveryIssue(providerName,
                            NaruModelDiscoveryIssue.Kind.FILTERED,
                            "declared model/models " + declared + " not reported by provider (found " + ids + ")"));
                }
                ids = filtered;
            }
            if (ids.isEmpty() && !issues.containsKey(providerName)) {
                String why = statusMessage(p, context);
                issues.put(providerName, new NaruModelDiscoveryIssue(providerName,
                        NaruModelDiscoveryIssue.Kind.EMPTY,
                        why == null ? "no models reported by provider" : why));
            }
            for (String m : ids) {
                if (!NBlankable.isBlank(m)) {
                    NaruModelKey k = new NaruModelKey(p.name(), m);
                    // the catalog is enumerated outside any task, so the filter sees a
                    // null task here: a denied model never reaches a listing, a
                    // positional index, a '/model use' resolution or best-fit selection
                    if (isModelAllowed(k, null)) {
                        set.add(k);
                    }
                }
            }
        }
        String sessionKey = discoverySessionKey(session);
        if (issues.isEmpty()) {
            modelDiscoveryIssues.remove(sessionKey);
        } else {
            modelDiscoveryIssues.put(sessionKey, Collections.unmodifiableMap(issues));
        }
        List<NaruModelKey> a = new ArrayList<>(set);
        // (provider,model) is now unique => this is a total order => a stable index
        a.sort(Comparator.comparing(NaruModelKey::provider).thenComparing(NaruModelKey::model));
        return a;
    }

    @Override
    public List<NaruModelDiscoveryIssue> modelDiscoveryIssues(NaruSession session) {
        String key = discoverySessionKey(session);
        Map<String, NaruModelDiscoveryIssue> issues = modelDiscoveryIssues.get(key);
        if (issues == null && !modelProviders.isEmpty()) {
            // no pass has run in this session yet: run the same single discovery path
            modelsKeys(session);
            issues = modelDiscoveryIssues.get(key);
        }
        if (issues == null || issues.isEmpty()) {
            return List.of();
        }
        List<NaruModelDiscoveryIssue> out = new ArrayList<>(issues.values());
        out.sort(Comparator.comparing(NaruModelDiscoveryIssue::provider));
        return out;
    }

    private static String discoverySessionKey(NaruSession session) {
        if (session == null) {
            return "";
        }
        try {
            return String.valueOf(session.uuid());
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static String statusMessage(NaruModelProvider p, NaruModelContext context) {
        try {
            String s = p.statusMessage(context);
            return s == null || s.isBlank() ? null : s.trim();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String describeError(Throwable e) {
        String m = e.getMessage();
        String type = e.getClass().getSimpleName();
        return m == null || m.isBlank() ? type : type + ": " + m;
    }

    /**
     * The model ids an instance declares through its {@code model}/{@code models}
     * params (a registration's pin / subset), or null when it declares none and
     * therefore lists whatever its type enumerates.
     */
    private static Set<String> declaredModels(NaruModelProvider p) {
        Set<String> out = new LinkedHashSet<>();
        boolean any = false;
        String single = p.rawParam("model").orNull();
        if (!NBlankable.isBlank(single)) {
            any = true;
            for (String s : single.split("[,\\s]+")) {
                if (!s.isBlank()) {
                    out.add(s.trim());
                }
            }
        }
        String many = p.rawParam("models").orNull();
        if (!NBlankable.isBlank(many)) {
            any = true;
            for (String s : many.split("[,\\s]+")) {
                if (!s.isBlank()) {
                    out.add(s.trim());
                }
            }
        }
        return any ? out : null;
    }

    @Override
    public NOptional<NaruModelProvider> provider(String provider) {
        return NOptional.ofNamed(modelProviders.get(NStringUtils.strip(provider).toLowerCase()), provider);
    }

    @Override
    public NOptional<NaruModelProtocol> protocol(NaruModelConfig model, NaruSession session) {
        return provider(model.provider())
                .flatMap(p -> p.getProtocol(model, NaruModelContext.of(session)));
    }

    @Override
    public NOptional<NaruModelKey> findModel(String keyOrName, NaruSession session) {
        // single resolution path: the session also honours the last '/model' listing
        // snapshot, which this method could not know about.
        return session.findModel(keyOrName).map(NaruModelConfig::key);
    }

    /**
     * Dispatch a tool call by name and return its string result.
     *
     * @throws IllegalArgumentException if the tool name is unknown
     */
    @Override
    public String dispatch(String name, Map<String, NElement> arguments, NaruTask task) {

        NaruTool tool = findTool(name).orNull();
        if (tool == null) {
            return "ERROR: Unknown tool '" + name + "'. Available tools: " + tools().keySet().stream().sorted().collect(Collectors.joining(", "));
        }
        // Central tool gate: the same check every domain makes, resolved against the
        // actor in effect for the statement that requested this call. An empty policy
        // (the default) allows, so this adds a choke point without changing behaviour.
        NaruResource resource = NaruResource.tool(tool.name(), tool.tags());
        NaruAccessDecision access = NaruAccessGuard.check(task, resource, NaruAction.CALL);
        if (!access.allowed()) {
            if (access.requiresApproval() && NaruAccessGuard.consumeApproval(task, resource, NaruAction.CALL)) {
                // a one-shot operator approval covers this exact call
            } else if (access.requiresApproval()) {
                net.thevpc.naru.api.access.NaruApprovalTicket ticket =
                        NaruAccessGuard.requestApproval(task, resource, NaruAction.CALL, access);
                String msg = NaruAccessGuard.approvalMessage(task, resource, NaruAction.CALL, access, ticket);
                if (task != null) {
                    task.addHistory(NaruMessage.engine(NMsg.ofC(msg).asWarning()));
                }
                return msg;
            } else {
                String deny = NaruAccessGuard.denyMessage(task, resource, NaruAction.CALL, access);
                if (task != null) {
                    task.addHistory(NaruMessage.engine(NMsg.ofC(deny).asError()));
                }
                return deny;
            }
        }
        try {
            return tool.execute(new NaruToolCallContextImpl(arguments, task));
        } catch (Exception e) {
            return "ERROR executing tool '" + name + "': " + e.getMessage();
        }
    }

    public NOptional<NaruDirective> findDirective(String name) {
        NaruDirective d = availableDirectives.get(name);
        if (d == null) {
            String s = directiveAliases.get(name);
            if (s != null) {
                d = availableDirectives.get(s);
            }
            if (d == null) {
                return NOptional.ofNamedEmpty(NMsg.ofC("directive '%s'", name));
            }
        }
        return NOptional.of(d);
    }

    @Override
    public void dispatchSlash(String name, String argument, NaruTask task) {
        NaruDirective dir = findDirective(name).orNull();
        if (dir == null) {
            task.addHistory(NaruMessage.engine(NMsg.ofC("ERROR: Unknown tool '" + name + "'. Available tools: " + availableDirectives.keySet()).asError()));
            return;
        }
        task.invokeDirective(dir, new NaruDirectiveCallContextImpl(name, argument, task));
    }

    /**
     * Dispatch a tool call by name and return its string result.
     *
     * @throws IllegalArgumentException if the tool name is unknown
     */
    @Override
    public String dispatch(NaruToolCall toolCall, NaruTask context) {
        return dispatch(toolCall.getName(), toolCall.getArguments(), context);
    }

    @Override
    public boolean isEmpty() {
        if (!toolsetProviders.isEmpty()) {
            return false;
        }
        if (!activeToolsets.isEmpty()) {
            return false;
        }
        if (!availableDirectives.isEmpty()) {
            return false;
        }
        if (!directiveAliases.isEmpty()) {
            return false;
        }
        if (!modelProviders.isEmpty()) {
            return false;
        }
        return tools().isEmpty();
    }

    @Override
    public Map<String, NaruToolTag> availableTags() {
        return new HashMap<>(availableToolTags);
    }

    @Override
    public NOptional<NaruToolTag> findAvailableTag(String name) {
        return NOptional.ofNamed(availableToolTags.get(NNameFormat.LOWER_KEBAB_CASE.format(name)), name);
    }

    @Override
    public Set<String> toolNames() {
        return Collections.unmodifiableSet(tools().keySet());
    }

    @Override
    public List<NaruSessionExtension> sessionExtensions() {
        return Collections.unmodifiableList(sessionExtensions);
    }

    @Override
    public <T extends NaruSessionExtension> NOptional<T> extension(String name, Class<T> as) {
        if (name == null) {
            return NOptional.ofNamedEmpty(NMsg.ofC("session extension '%s'", name));
        }
        for (NaruSessionExtension e : sessionExtensions) {
            if (e.name().equals(name) && as.isInstance(e)) {
                return NOptional.of(as.cast(e));
            }
        }
        return NOptional.ofNamedEmpty(NMsg.ofC("session extension '%s'", name));
    }

    @Override
    public void close() {
        closeToolsets();
        for (NaruSessionExtension e : sessionExtensions) {
            try {
                e.close();
            } catch (Exception ex) {
                // a misbehaving extension must not prevent the others from closing
                session.log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed to close: %s", e.name(), ex.getMessage()).asError());
            }
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>The instance is kept like a discovered one and is brought up immediately, so an
     * extension with durable state sees what it saved under this session rather than
     * starting from nothing.
     */
    @Override
    public NaruRegistry registerSessionExtension(NaruSessionExtension extension) {
        if (extension == null) {
            return this;
        }
        for (NaruSessionExtension e : sessionExtensions) {
            if (e.name().equals(extension.name())) {
                return this;
            }
        }
        sessionExtensions.add(extension);
        sessionExtensions.sort(Comparator.comparingInt(NaruSessionExtension::order));
        if (session instanceof NaruSessionImpl) {
            ((NaruSessionImpl) session).openSessionExtension(extension);
        }
        return this;
    }

    public NaruRegistry registerDefaults() {
        this.registerToolsetProvider(new NaruBuiltinToolsetProvider());
        this.registerDirectiveProvider(new NaruBuiltinDirectiveProvider());
        this.registerToolTagProvider(new NaruBuiltinToolTagProvider());
        this.registerConfigKeyProvider(new NaruCoreConfigKeyProvider());
        for (NaruToolTagProvider provider : loadServices(NaruToolTagProvider.class)) {
            this.registerToolTagProvider(provider);
        }
        for (NaruToolsetProvider provider : loadServices(NaruToolsetProvider.class)) {
            this.registerToolsetProvider(provider);
        }
        // classes with @NaruTool methods, discovered like any other extension; each session loads
        // its own instances, so tool state is never shared between sessions
        for (NaruToolContainer container : loadServices(NaruToolContainer.class)) {
            this.registerToolsetProvider(NaruTools.provider(container.getClass().getName(), () -> container));
        }
        for (NaruDirectiveProvider provider : loadServices(NaruDirectiveProvider.class)) {
            this.registerDirectiveProvider(provider);
        }
        for (NaruModelProvider provider : loadServices(NaruModelProvider.class)) {
            this.registerModelProvider(provider);
        }
        for (NaruConfigKeyProvider provider : loadServices(NaruConfigKeyProvider.class)) {
            this.registerConfigKeyProvider(provider);
        }
        for (NaruPromptMode mode : loadServices(NaruPromptMode.class)) {
            this.declareMode(mode);
        }
        // Unlike the loops above, these instances are retained: a session extension owns
        // mutable per-session state, so the very same object has to answer the prompt,
        // load and save hooks. Creating them per-lookup would silently split the state.
        for (NaruSessionExtension extension : loadServices(NaruSessionExtension.class)) {
            if (sessionExtensions.stream().anyMatch(x -> x.name().equals(extension.name()))) {
                continue;
            }
            sessionExtensions.add(extension);
        }
        sessionExtensions.sort(Comparator.comparingInt(NaruSessionExtension::order));
        // Compactors are session-agnostic and stateless between calls, so unlike session
        // extensions they are resolved per lookup rather than retained. That keeps a
        // compactor free of session state it would otherwise be tempted to cache, which is
        // what lets one instance serve sibling tasks concurrently.
        for (NaruContextCompactor compactor : loadServices(NaruContextCompactor.class)) {
            if (!compactors.isEmpty()) {
                // first discovered wins, matching the registration order of every other SPI
                // here: a second compactor on the classpath would otherwise silently
                // depend on ServiceLoader ordering to be the chosen one
                continue;
            }
            compactors.add(compactor);
        }
        return this;
    }

    private <T> List<T> loadServices(Class<T> zz) {
        List<T> all = new ArrayList<>(NServiceLoader.of(zz, null, classLoader.asClassLoader()).loadAll(null));
        // instances registered with nuts (NExtensions.registerInstance) are components too, so a
        // host can hand over a configured object instead of a class to instantiate. They come
        // last, so an instance replaces a classpath provider of the same name, and being one
        // object for the whole nuts workspace, every session sees the same instance
        NExtensions.get().ifPresent(x -> all.addAll(x.getExtensionObjects(zz)));
        return all;
    }

    @Override
    public NOptional<NaruContextCompactor> compactor() {
        if (compactors.isEmpty()) {
            return NOptional.ofNamedEmpty(NMsg.ofC("no context compactor is installed"));
        }
        return NOptional.of(compactors.get(0));
    }

    // ── Convenience factory ────────────────────────────────────────────────────

}
