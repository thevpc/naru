package net.thevpc.naru.spring;

import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.server.NaruHttpTurnServer;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaruSpringStarterTest {
    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @Test
    void autoConfigurationCreatesWorkspaceAndOptionalServer() throws Exception {
        System.setProperty("naru.userHome", Files.createTempDirectory("naru-spring-home-").toString());
        NaruProperties props = new NaruProperties();
        props.setProjectDir(Files.createTempDirectory("naru-spring-project-").toString());
        props.setModel("scripted/default");
        props.getServer().setEnabled(true);
        props.getServer().setBindAddress("127.0.0.1");
        props.getServer().setPort(0);
        props.getServer().setToken("spring-token");
        NaruAutoConfiguration cfg = new NaruAutoConfiguration();
        NaruWorkspace ws = cfg.naruWorkspace(props);
        assertNotNull(ws);
        NaruHttpTurnServer server = cfg.naruHttpTurnServer(ws, props, new org.springframework.core.env.StandardEnvironment());
        try {
            assertTrue(server.port() > 0);
            var health = (org.springframework.boot.health.contributor.HealthIndicator)
                    cfg.naruHealthIndicator(ws);
            assertEquals("UP", health.health().getStatus().getCode());
            NaruActuatorEndpoint endpoint = cfg.naruActuatorEndpoint(ws);
            assertTrue(endpoint.status().containsKey("projectDirectory"));
            assertEquals("UP", health.health().getStatus().getCode());
        } finally {
            if (server != null) server.close();
        }
    }
}
