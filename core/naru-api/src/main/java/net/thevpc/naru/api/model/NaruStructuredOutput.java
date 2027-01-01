package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSource;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NPairElement;
import net.thevpc.nuts.util.NBlankable;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Structured-output helper for Java records, POJOs, collections and maps.
 *
 * <p>Works with every provider because it asks the model for JSON through a prompt
 * (the same portability trick LangChain/Spring AI use when a wire has no native schema
 * parameter) and parses a fenced or bare JSON object into a typed Java value. Use
 * {@link #schema(Class)} / {@link #instructions(Class)} to inspect the contract shown to
 * the model, or {@link #ask(NaruTask, NaruModelConfig, String, Class)} for a one-call helper.
 */
public final class NaruStructuredOutput {

    private NaruStructuredOutput() {
    }

    /** Parse model text (including ```json fences) into a typed Java object. */
    public static <T> T parse(String text, Class<T> type) {
        if (type == null) throw new IllegalArgumentException("type is required");
        if (text == null || text.isBlank()) throw new IllegalArgumentException("structured response is empty");
        String json = extractJson(text);
        NElement element;
        try {
            element = NElementReader.ofJson().read(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("response is not valid JSON: " + e.getMessage(), e);
        }
        return convert(element, type, type);
    }

    /** Convert an already-parsed element into a typed Java value. */
    public static <T> T fromElement(NElement element, Class<T> type) {
        return convert(element, type, type);
    }

    /** Ask a provider for a JSON value matching {@code type} and parse the reply. */
    public static <T> T ask(NaruModelProvider provider, NaruModelConfig model, NaruModelContext context,
                            String prompt, Class<T> type) {
        if (provider == null) throw new IllegalArgumentException("provider is required");
        if (model == null) throw new IllegalArgumentException("model is required");
        if (prompt == null || prompt.isBlank()) throw new IllegalArgumentException("prompt is required");
        NaruModelProtocol protocol = provider.getProtocol(model, context).get();
        String system = "Return only a JSON value matching this schema. Do not add prose or code fences.\n"
                + "JSON Schema: " + schemaText(type);
        List<NaruMessage> messages = new ArrayList<>();
        messages.add(NaruMessage.system(system));
        messages.add(NaruMessage.user(prompt));
        NaruResponse response = protocol.chat(new NaruModelRequest(messages, Map.of()), context);
        NaruMessage msg = response == null ? null : response.getMessage();
        if (msg == null) throw new IllegalStateException("model returned no structured response");
        return parse(msg.getFilteredContent(), type);
    }

    /** Session-bound convenience using the task's configured model. */
    public static <T> T ask(NaruTask task, NaruModelConfig model, String prompt, Class<T> type) {
        if (task == null) throw new IllegalArgumentException("task is required");
        NaruModelConfig use = model == null ? task.model() : model;
        if (use == null) throw new IllegalArgumentException("no model selected");
        String system = "Return only a JSON value matching this schema. Do not add prose or code fences.\n"
                + "JSON Schema: " + schemaText(type);
        List<NaruMessage> messages = new ArrayList<>();
        messages.add(NaruMessage.system(system).setSource(NaruSource.SYSTEM));
        messages.add(NaruMessage.user(prompt));
        NaruResponse response = task.chat(use,
                new NaruModelRequest(messages, task.context(NaruSource.values()).env()));
        NaruMessage msg = response == null ? null : response.getMessage();
        if (msg == null) throw new IllegalStateException("model returned no structured response");
        return parse(msg.getFilteredContent(), type);
    }

    /** Prompt instructions documenting the expected JSON schema. */
    public static String instructions(Class<?> type) {
        return "Return only a JSON value matching this schema:\n" + schemaText(type);
    }

    /** JSON Schema-ish element for a Java type (records/POJO fields, collections, maps). */
    public static NElement schema(Class<?> type) {
        return schemaFor(type, new LinkedHashSet<>());
    }

    public static String schemaText(Class<?> type) {
        return NElementWriter.ofJson().formatPlain(schema(type));
    }

    private static NElement schemaFor(Type type, Set<Class<?>> visiting) {
        Class<?> raw = rawClass(type);
        if (raw == null || raw == Object.class) return NElement.ofObjectBuilder().build();
        if (raw == String.class || raw == Character.class || raw == char.class
                || raw == Instant.class || raw.isEnum()) {
            return NElement.ofObjectBuilder().set("type", "string").build();
        }
        if (raw == boolean.class || raw == Boolean.class) {
            return NElement.ofObjectBuilder().set("type", "boolean").build();
        }
        if (raw == int.class || raw == long.class || raw == short.class || raw == byte.class
                || raw == Integer.class || raw == Long.class || raw == Short.class || raw == Byte.class) {
            return NElement.ofObjectBuilder().set("type", "integer").build();
        }
        if (Number.class.isAssignableFrom(raw) || raw.isPrimitive() && raw != void.class) {
            return NElement.ofObjectBuilder().set("type", "number").build();
        }
        if (raw.isArray() || Collection.class.isAssignableFrom(raw)) {
            Type itemType = raw.isArray() ? raw.getComponentType() : typeArgument(type, 0);
            return NElement.ofObjectBuilder().set("type", "array").set("items", schemaFor(itemType, visiting)).build();
        }
        if (Map.class.isAssignableFrom(raw)) {
            return NElement.ofObjectBuilder().set("type", "object")
                    .set("additionalProperties", schemaFor(typeArgument(type, 1), visiting)).build();
        }
        if (Optional.class.isAssignableFrom(raw)) {
            return schemaFor(typeArgument(type, 0), visiting);
        }
        if (!visiting.add(raw)) {
            return NElement.ofObjectBuilder().set("type", "object").build();
        }
        try {
            var props = NElement.ofObjectBuilder();
            var required = NElement.ofArrayBuilder();
            if (raw.isRecord()) {
                for (RecordComponent c : raw.getRecordComponents()) {
                    props.set(c.getName(), schemaFor(c.getGenericType(), visiting));
                    required.add(c.getName());
                }
            } else {
                for (Field f : fieldsFor(raw)) {
                    props.set(f.getName(), schemaFor(f.getGenericType(), visiting));
                    if (!f.getType().isPrimitive() && !Optional.class.isAssignableFrom(f.getType())) {
                        required.add(f.getName());
                    }
                }
            }
            var obj = NElement.ofObjectBuilder().set("type", "object").set("properties", props.build());
            if (!required.build().asArray().get().children().isEmpty()) obj.set("required", required.build());
            return obj.build();
        } finally {
            visiting.remove(raw);
        }
    }

    private static Type typeArgument(Type type, int index) {
        if (type instanceof ParameterizedType pt && pt.getActualTypeArguments().length > index) {
            return pt.getActualTypeArguments()[index];
        }
        return String.class;
    }

    private static Class<?> rawClass(Type type) {
        if (type instanceof Class<?> c) return c;
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> c) return c;
        return null;
    }

    private static List<Field> fieldsFor(Class<?> type) {
        List<Field> out = new ArrayList<>();
        Class<?> c = type;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) || Modifier.isTransient(mod) || f.isSynthetic()) continue;
                boolean duplicate = false;
                for (Field old : out) if (old.getName().equals(f.getName())) duplicate = true;
                if (!duplicate) out.add(f);
            }
            c = c.getSuperclass();
        }
        return out;
    }

    private static String extractJson(String text) {
        String trimmed = text.trim();
        int fence = trimmed.indexOf("```");
        if (fence >= 0) {
            int start = trimmed.indexOf('\n', fence + 3);
            if (start >= 0) {
                int end = trimmed.indexOf("```", start + 1);
                if (end > start) trimmed = trimmed.substring(start + 1, end).trim();
            }
        }
        // find first JSON object/array and balance nested braces outside strings
        int start = -1;
        char open = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '{' || c == '[') {
                start = i;
                open = c;
                break;
            }
        }
        if (start < 0) return trimmed;
        char close = open == '{' ? '}' : ']';
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) return trimmed.substring(start, i + 1);
            }
        }
        return trimmed.substring(start);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> T convert(NElement element, Type type, Class<T> requested) {
        if (element == null || element.isNull()) {
            if (requested.isPrimitive()) throw new IllegalArgumentException("null for primitive " + requested);
            return null;
        }
        Class<?> raw = rawClass(type);
        if (raw == null || raw == Object.class) return (T) element;
        if (raw == NElement.class) return (T) element;
        if (raw == String.class) {
            String s = element.asStringValue().orNull();
            return (T) (s != null ? s : NElementWriter.ofJson().formatPlain(element));
        }
        if (raw == boolean.class || raw == Boolean.class) {
            return (T) element.asBooleanValue().orElse(Boolean.parseBoolean(element.toString()));
        }
        if (raw == char.class || raw == Character.class) {
            String s = element.asStringValue().orNull();
            return (T) Character.valueOf(s == null || s.isEmpty() ? '\0' : s.charAt(0));
        }
        if (raw == int.class || raw == Integer.class) return (T) Integer.valueOf(number(element).intValue());
        if (raw == long.class || raw == Long.class) return (T) Long.valueOf(number(element).longValue());
        if (raw == short.class || raw == Short.class) return (T) Short.valueOf(number(element).shortValue());
        if (raw == byte.class || raw == Byte.class) return (T) Byte.valueOf(number(element).byteValue());
        if (raw == double.class || raw == Double.class) return (T) Double.valueOf(number(element).doubleValue());
        if (raw == float.class || raw == Float.class) return (T) Float.valueOf(number(element).floatValue());
        if (raw == BigDecimal.class) {
            String n = number(element).toString();
            return (T) (n.contains(".") ? new BigDecimal(n) : new BigDecimal(number(element).longValue()));
        }
        if (raw == BigInteger.class) return (T) BigInteger.valueOf(number(element).longValue());
        if (raw == Instant.class) {
            String s = element.asStringValue().orNull();
            return (T) Instant.parse(s);
        }
        if (raw.isEnum()) {
            String s = element.asStringValue().orNull();
            if (s == null) s = element.toString();
            for (Object c : raw.getEnumConstants()) {
                if (((Enum<?>) c).name().equalsIgnoreCase(s)) return (T) c;
            }
            throw new IllegalArgumentException("unknown " + raw.getSimpleName() + " value '" + s + "'");
        }
        if (Optional.class.isAssignableFrom(raw)) {
            return (T) Optional.ofNullable(convert(element, typeArgument(type, 0), Object.class));
        }
        if (raw.isArray()) {
            if (!element.isAnyArray()) throw new IllegalArgumentException("expected JSON array for " + raw.getSimpleName());
            NArrayElement arr = element.asArray().get();
            Object out = Array.newInstance(raw.getComponentType(), arr.children().size());
            for (int i = 0; i < arr.children().size(); i++) {
                Array.set(out, i, convert(arr.children().get(i), raw.getComponentType(), raw.getComponentType()));
            }
            return (T) out;
        }
        if (Collection.class.isAssignableFrom(raw)) {
            if (!element.isAnyArray()) throw new IllegalArgumentException("expected JSON array for " + raw.getSimpleName());
            Collection out;
            if (Set.class.isAssignableFrom(raw)) out = new LinkedHashSet();
            else out = new ArrayList();
            Type itemType = typeArgument(type, 0);
            for (NElement child : element.asArray().get().children()) {
                out.add(convert(child, itemType, rawClass(itemType)));
            }
            return (T) out;
        }
        if (Map.class.isAssignableFrom(raw)) {
            NObjectElement obj = element.asObject().orNull();
            if (obj == null) throw new IllegalArgumentException("expected JSON object for " + raw.getSimpleName());
            Map out = new LinkedHashMap();
            Type valueType = typeArgument(type, 1);
            for (NPairElement pair : obj.namedPairs()) {
                out.put(pair.key().asStringValue().orElse(""),
                        convert(pair.value(), valueType, rawClass(valueType)));
            }
            return (T) out;
        }
        NObjectElement obj = element.asObject().orNull();
        if (obj == null) throw new IllegalArgumentException("expected JSON object for " + raw.getSimpleName());
        try {
            if (raw.isRecord()) {
                RecordComponent[] components = raw.getRecordComponents();
                Class<?>[] paramTypes = new Class<?>[components.length];
                Object[] args = new Object[components.length];
                for (int i = 0; i < components.length; i++) {
                    paramTypes[i] = components[i].getType();
                    NElement v = obj.get(components[i].getName()).orNull();
                    if (v == null) v = obj.get(camel(components[i].getName())).orNull();
                    args[i] = convert(v, components[i].getGenericType(), paramTypes[i]);
                }
                Constructor<?> ctor = raw.getDeclaredConstructor(paramTypes);
                ctor.setAccessible(true);
                return (T) ctor.newInstance(args);
            }
            Constructor<?> ctor = raw.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object out = ctor.newInstance();
            for (Field f : fieldsFor(raw)) {
                NElement v = obj.get(f.getName()).orNull();
                if (v == null) v = obj.get(camel(f.getName())).orNull();
                if (v == null) continue;
                f.setAccessible(true);
                f.set(out, convert(v, f.getGenericType(), f.getType()));
            }
            return (T) out;
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("cannot map JSON to " + raw.getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    private static Number number(NElement e) {
        Number n = e.asNumberValue().orNull();
        if (n != null) return n;
        String s = e.asStringValue().orNull();
        if (s != null) {
            try {
                return s.contains(".") ? Double.valueOf(s) : Long.valueOf(s);
            } catch (NumberFormatException ignored) {
            }
        }
        throw new IllegalArgumentException("expected number, got " + NElementWriter.ofJson().formatPlain(e));
    }

    private static String camel(String name) {
        if (name == null || name.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        boolean upper = false;
        for (char c : name.toCharArray()) {
            if (c == '_' || c == '-') { upper = true; continue; }
            sb.append(upper ? Character.toUpperCase(c) : c);
            upper = false;
        }
        return sb.toString();
    }
}
