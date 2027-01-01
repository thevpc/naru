package net.thevpc.naru.spring;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Actuator endpoint exposing NARU workspace/session status at {@code /actuator/naru}. */
@Endpoint(id = "naru")
public class NaruActuatorEndpoint {
    private final NaruWorkspace workspace;

    public NaruActuatorEndpoint(NaruWorkspace workspace) {
        this.workspace = workspace;
    }

    @ReadOperation
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("apiVersion", String.valueOf(workspace.apiVersion()));
        out.put("implVersion", String.valueOf(workspace.implVersion()));
        out.put("projectDirectory", String.valueOf(workspace.projectDirectory()));
        List<Map<String, Object>> live = new ArrayList<>();
        for (NaruSession s : workspace.sessions()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", s.uuid());
            item.put("name", s.name());
            item.put("running", s.isRunning());
            live.add(item);
        }
        out.put("liveSessions", live);
        try {
            out.put("savedSessions", workspace.sessionCatalog().list().size());
        } catch (RuntimeException ignored) {
            out.put("savedSessions", -1);
        }
        return out;
    }

    @ReadOperation
    public Map<String, Object> session(@Selector String id) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        NaruSession s = workspace.session(id).orNull();
        if (s == null) {
            out.put("live", false);
            return out;
        }
        out.put("live", true);
        out.put("name", s.name());
        out.put("running", s.isRunning());
        out.put("pendingInputs", s.pendingInputs().size());
        out.put("tasks", s.tasks().size());
        return out;
    }
}
