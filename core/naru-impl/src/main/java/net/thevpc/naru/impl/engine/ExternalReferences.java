package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NPairElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Named external references (OpenCode's {@code references} configuration block).
 *
 * <p>A reference is a named alias for a local directory or file outside the project, e.g.
 * {@code references: { docs: { path: "../product-docs", description: "Product docs" } }}.
 * Descriptions are delivered to the model as system context with the resolved path so the
 * file tools can read them; the normal access policy is still checked, so a denied path is
 * not advertised.
 */
public final class ExternalReferences {

    public static final String CONFIG_KEY = "references";
    public static final String CONFIG_ALT_KEY = "naru.references";

    public record Reference(String alias, NPath path, String description) {
    }

    private ExternalReferences() {
    }

    public static List<Reference> discover(NaruTask task) {
        if (task == null) return List.of();
        NaruSession session = task.session();
        if (session == null) return List.of();
        Map<String, NElement> merged = new LinkedHashMap<>();
        collect(session, CONFIG_KEY, merged);
        collect(session, CONFIG_ALT_KEY, merged);
        List<Reference> out = new ArrayList<>();
        NPath base = session.sessionDir();
        for (Map.Entry<String, NElement> e : merged.entrySet()) {
            String alias = e.getKey();
            if (NBlankable.isBlank(alias)) continue;
            NElement value = e.getValue();
            String pathText = null;
            String desc = null;
            if (value != null && value.isAnyString()) {
                pathText = value.asStringValue().orNull();
            } else if (value != null) {
                NObjectElement o = value.asObject().orNull();
                if (o != null) {
                    pathText = o.getStringValue("path").orNull();
                    desc = o.getStringValue("description").orNull();
                }
            }
            if (NBlankable.isBlank(pathText)) continue;
            String raw = pathText.trim();
            NPath path;
            if (raw.startsWith("~/") || raw.equals("~")) {
                path = NPath.ofUserHome().resolve(raw.length() > 2 ? raw.substring(2) : "");
            } else if (raw.startsWith("/") || raw.matches("^[A-Za-z]:[\\\\/].*")) {
                path = NPath.of(raw);
            } else {
                path = base == null ? NPath.of(raw) : base.resolve(raw);
            }
            path = path.toAbsolute().normalize();
            if (!path.exists()) continue;
            NaruResourceType type = path.isDirectory() ? NaruResourceType.DIR : NaruResourceType.FILE;
            NaruResource resource = NaruResource.of(type, path.toString());
            NaruAccessDecision decision = NaruAccessGuard.check(task, resource, NaruAction.READ);
            if (!decision.allowed()) continue;
            out.add(new Reference(alias.trim(), path, NBlankable.isBlank(desc) ? null : desc.trim()));
        }
        return out;
    }

    private static void collect(NaruSession session, String key, Map<String, NElement> out) {
        NElement el = NaruTaskConfig.find(session, key).orNull();
        if (el == null || el.isNull()) return;
        NObjectElement obj = el.asObject().orNull();
        if (obj == null) return;
        for (NPairElement pair : obj.namedPairs()) {
            String alias = pair.key().asStringValue().orNull();
            if (!NBlankable.isBlank(alias)) {
                out.put(alias.trim(), pair.value());
            }
        }
    }

    public static String render(List<Reference> refs) {
        if (refs == null || refs.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("### EXTERNAL REFERENCES:\n");
        for (Reference r : refs) {
            sb.append("- ").append(r.alias()).append(": ").append(r.path());
            if (r.description() != null) {
                sb.append(" — ").append(r.description());
            }
            sb.append('\n');
        }
        sb.append("Use these paths with the file tools when the task refers to the named reference.");
        return sb.toString();
    }
}
