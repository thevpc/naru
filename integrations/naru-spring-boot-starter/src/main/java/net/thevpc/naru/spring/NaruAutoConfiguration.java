package net.thevpc.naru.spring;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruVisibility;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.server.NaruHttpTurnServer;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring Boot auto-configuration for embedding NARU:
 * <ul>
 *   <li>a {@link NaruWorkspace} singleton rooted at {@code naru.project-dir};</li>
 *   <li>an optional {@link NaruHttpTurnServer} with REST/SSE/web/HITL/approvals when
 *       {@code naru.server.enabled=true};</li>
 *   <li>a Spring Boot Actuator health contributor and {@code /actuator/naru} endpoint when
 *       Actuator is on the classpath.</li>
 * </ul>
 */
@AutoConfiguration
@EnableConfigurationProperties(NaruProperties.class)
@ConditionalOnClass(NaruWorkspace.class)
public class NaruAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NaruWorkspace naruWorkspace(NaruProperties properties) {
        NaruWorkspace workspace = NaruWorkspace.of();
        if (properties.getProjectDir() != null && !properties.getProjectDir().isBlank()) {
            workspace.projectDirectory(NPath.of(properties.getProjectDir().trim()));
        }
        if (properties.getModel() != null && !properties.getModel().isBlank()) {
            workspace.agentEnv().put("model", NElement.of(properties.getModel().trim()), NaruVisibility.PRIVATE);
        }
        if (properties.getServer().getTags() != null && !properties.getServer().getTags().isBlank()) {
            workspace.agentEnv().put("naru.server.tags", NElement.of(properties.getServer().getTags().trim()),
                    NaruVisibility.PRIVATE);
        }
        return workspace;
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "naru.server", name = "enabled", havingValue = "true")
    public NaruHttpTurnServer naruHttpTurnServer(NaruWorkspace workspace, NaruProperties properties,
                                                 Environment environment) throws Exception {
        NaruProperties.Server cfg = properties.getServer();
        String token = cfg.getToken();
        if (token == null || token.isBlank()) token = environment.getProperty("naru.server.token");
        if (token == null || token.isBlank()) token = environment.getProperty("NARU_SERVER_TOKEN");
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("naru.server.enabled=true requires naru.server.token or NARU_SERVER_TOKEN");
        }
        String model = properties.getModel();
        if (model == null || model.isBlank()) model = environment.getProperty("naru.model");
        NaruModelConfig modelConfig = model == null || model.isBlank() ? null : new NaruModelConfig(NaruModelKey.of(model));
        NaruHttpTurnServer server = new NaruHttpTurnServer(workspace, token, modelConfig);
        return server.start(cfg.getBindAddress(), cfg.getPort());
    }

    @Bean
    @ConditionalOnMissingBean(name = "naruHealthIndicator")
    @ConditionalOnClass(name = {"org.springframework.boot.health.contributor.HealthIndicator",
            "org.springframework.boot.health.contributor.Health"})
    public org.springframework.boot.health.contributor.HealthIndicator naruHealthIndicator(NaruWorkspace workspace) {
        return () -> {
            try {
                int live = workspace.sessions().size();
                return org.springframework.boot.health.contributor.Health.up()
                        .withDetail("projectDirectory", String.valueOf(workspace.projectDirectory()))
                        .withDetail("liveSessions", live)
                        .withDetail("implVersion", String.valueOf(workspace.implVersion()))
                        .build();
            } catch (RuntimeException e) {
                return org.springframework.boot.health.contributor.Health.down(e).build();
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "org.springframework.boot.actuate.endpoint.annotation.Endpoint")
    public NaruActuatorEndpoint naruActuatorEndpoint(NaruWorkspace workspace) {
        return new NaruActuatorEndpoint(workspace);
    }
}
