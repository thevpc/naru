package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.util.NLiteral;
import net.thevpc.nuts.util.NOptional;
import net.thevpc.nuts.util.NStringUtils;

import java.util.*;

public abstract class AbstractNaruModelProvider implements NaruModelProvider {
    private String name;
    private String type;
    private final Map<String, String> params = new HashMap<>();
    private final String[] defaultEnvKeys;

    public AbstractNaruModelProvider(String name,String[] defaultEnvKeys) {
        this.name = name;
        this.type = name;
        this.defaultEnvKeys = defaultEnvKeys;
    }

    public String[] defaultEnvKey() {
        return defaultEnvKeys;
    }

    /**
     * Resolution order for this instance's key (design doc §6): the instance's own
     * value ({@code $NAME} references resolved now against the layered env, so a
     * rotated export needs no re-registration) → the layered env itself — session
     * env first, then agent env, then the system environment — first under the
     * instance-scoped name {@code <instance id>.<param>}, then under the type's
     * default env keys. An unresolved {@code $NAME} is not a value: it falls
     * through, which is how a registration "finds its key by itself".
     */
    public NOptional<String> apiKey(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "apiKey", NaruSession.class)) {
            return apiKey(NaruModelLegacy.session(context));
        }
        for (String s : new String[]{"apiKey","apikey","key"}) {
            String own = params.get(s);
            if (!NBlankable.isBlank(own)) {
                NOptional<String> resolved = NaruModelRegistration.interpolate(
                        own, NaruModelRegistration.envResolver(context));
                if (resolved.isPresent() && !NBlankable.isBlank(resolved.get())) {
                    return NOptional.of(NStringUtils.strip(resolved.get()));
                }
            }
            String key = context.envValue(name() + "." + s);
            if (!NBlankable.isBlank(key)) {
                return NOptional.of(key);
            }
        }
        String[] de = defaultEnvKey();
        if (de != null) {
            for (String d : de) {
                String z = context.envValue(d);
                if (!NBlankable.isBlank(z)) {
                    return NOptional.of(z);
                }
            }
        }
        return NOptional.ofNamedEmpty("api key for "+name());
    }


    @Override
    public String name() {
        return name;
    }

    @Override
    public String type() {
        return type;
    }

    /**
     * A fresh instance of the same implementation under another id: constructed
     * from the provider's no-arg constructor (constructor defaults, empty params)
     * — nothing is copied from this instance, registration params are applied by
     * the caller afterwards.
     */
    @Override
    public NaruModelProvider newInstance(String id) {
        String nid = id == null ? null : NStringUtils.stripToNull(id);
        if (nid == null) {
            throw new NIllegalArgumentException(NMsg.ofC("missing instance id"));
        }
        try {
            AbstractNaruModelProvider p = (AbstractNaruModelProvider) getClass().getDeclaredConstructor().newInstance();
            p.name = nid;
            p.type = this.type;
            return p;
        } catch (ReflectiveOperationException e) {
            throw new NIllegalArgumentException(NMsg.ofC("cannot create instance '%s' of provider type '%s' : %s", nid, type, e));
        }
    }

    public boolean isEnabled() {
        NOptional<String> p = getParam("enabled");
        if (!p.isPresent()) {
            return true;
        }
        NOptional<Boolean> b = NLiteral.of(p.get()).asBoolean();
        if (b.isPresent()) {
            return b.get();
        }
        return true;
    }

    public void setEnabled(boolean enabled) {
        setParam("enabled", String.valueOf(enabled));
    }

    @Override
    public void setParam(String name, String value) {
        if (name != null) {
            String old = params.get(name);
            if (!Objects.equals(old, value)) {
                if (value != null) {
                    params.put(name, value);
                } else {
                    params.remove(name);
                }
                onParamChanged(name, value);
            }
        }
    }

    protected void onParamChanged(String name, String value) {

    }

    @Override
    public Set<String> getParamNames() {
        return new HashMap<>(params).keySet();
    }


    protected NOptional<String> getSecureParam(String name) {
        return NOptional.ofNamed(params.get(name), name);
    }

    @Override
    public NOptional<String> getParam(String name) {
        if ("apikey".toLowerCase().equals(name) || "api_key".toLowerCase().equals(name)) {
            String val = params.get(name);
            if (NBlankable.isBlank(val)) {
                return NOptional.ofEmpty();
            }
            return NOptional.of("sk-***" + val.substring(val.length() - 4));
        }
        return NOptional.ofNamed(params.get(name), name);
    }

    /**
     * The stored parameter, unmasked: this is what config resolution reads
     * (the mask of {@link #getParam(String)} is a display concern).
     */
    @Override
    public NOptional<String> rawParam(String name) {
        return NOptional.ofNamed(name == null ? null : params.get(name), name);
    }

    /**
     * Config resolution order for any key of this instance (design doc §6): the
     * instance's own value — {@code $NAME} references resolved now against the
     * layered env (session → agent → system), so a rotated export needs no
     * re-registration — then that same layered env under
     * {@code <instance id>.<key>}. Empty when neither is set (or a {@code $NAME}
     * references an unset variable: an unresolved reference is not a value), so
     * the caller falls through to its own default.
     */
    /** @deprecated use {@link #configValue(String, NaruModelContext)} */
    @Deprecated
    public NOptional<String> configValue(String key, NaruSession session) {
        return configValue(key, NaruModelContext.of(session));
    }

    /**
     * The thinking control this instance declares through
     * {@code --thinking=...}, or empty when the provider's model preset decides.
     * A malformed declaration has already been rejected at write time; if one
     * reaches here (an env override, an old file), it is reported as absent rather
     * than guessed at.
     */
    protected NOptional<NaruThinkingCapability> declaredThinkingCapability(NaruModelContext context) {
        NOptional<String> value = configValue("thinkingCapability", context);
        if (value == null || !value.isPresent() || NBlankable.isBlank(value.orNull())) {
            // legacy provider-level spelling: <provider>.thinking=...
            value = configValue("thinking", context);
        }
        if (value == null || !value.isPresent() || NBlankable.isBlank(value.orNull())) {
            return NOptional.ofNamedEmpty("thinking");
        }
        try {
            return NOptional.of(NaruThinkingCapability.parse(value.get()));
        } catch (RuntimeException e) {
            return NOptional.ofNamedEmpty("thinking");
        }
    }

    public NOptional<String> configValue(String key, NaruModelContext context) {
        if (key != null) {
            String own = params.get(key);
            if (!NBlankable.isBlank(own)) {
                NOptional<String> resolved = NaruModelRegistration.interpolate(
                        own, NaruModelRegistration.envResolver(context));
                if (resolved.isPresent() && !NBlankable.isBlank(resolved.get())) {
                    return NOptional.of(NStringUtils.strip(resolved.get()));
                }
            }
            String env = context.envValue(name() + "." + key);
            if (!NBlankable.isBlank(env)) {
                return NOptional.of(env);
            }
        }
        return NOptional.ofEmpty();
    }

    /**
     * Locality resolution: an explicit {@code local} parameter
     * ({@code --local=true}, or the {@code <id>.local} env key) always decides;
     * otherwise the provider's own rule ({@link #defaultLocal(NaruModelContext)}) is
     * asked. Kept here so every provider supports the explicit override without
     * repeating the parse.
     */
    @Override
    public boolean isLocal(NaruModelContext context) {
        if (NaruModelLegacy.overrides(getClass(), NaruModelProvider.class, "isLocal", NaruSession.class)) {
            return isLocal(NaruModelLegacy.session(context));
        }
        NOptional<Boolean> own = configValue("local", context)
                .flatMap(x -> NLiteral.of(x).asBoolean());
        if (own.isPresent()) {
            return own.get();
        }
        return defaultLocal(context);
    }

    /**
     * The provider's own locality rule, used when no explicit {@code local}
     * parameter is set. Defaults to remote; a provider that talks to a
     * user-supplied url derives it from that url.
     */
    protected boolean defaultLocal(NaruModelContext context) {
        if (NaruModelLegacy.overridesDeclared(getClass(), AbstractNaruModelProvider.class, "defaultLocal", NaruSession.class)) {
            return defaultLocal(NaruModelLegacy.session(context));
        }
        return false;
    }

    /** @deprecated override {@link #defaultLocal(NaruModelContext)} */
    @Deprecated
    protected boolean defaultLocal(NaruSession session) {
        return defaultLocal(NaruModelContext.of(session));
    }
}
