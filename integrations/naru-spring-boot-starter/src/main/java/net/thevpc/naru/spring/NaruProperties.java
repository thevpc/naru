package net.thevpc.naru.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration properties for the NARU Spring Boot starter ({@code naru.*}). */
@ConfigurationProperties(prefix = "naru")
public class NaruProperties {
    private String projectDir;
    private String model;
    private final Server server = new Server();

    public String getProjectDir() { return projectDir; }
    public void setProjectDir(String projectDir) { this.projectDir = projectDir; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public Server getServer() { return server; }

    public static class Server {
        private boolean enabled = false;
        private String bindAddress = "127.0.0.1";
        private int port = 8765;
        private String token;
        private String tags;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getBindAddress() { return bindAddress; }
        public void setBindAddress(String bindAddress) { this.bindAddress = bindAddress; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }
        public String getTags() { return tags; }
        public void setTags(String tags) { this.tags = tags; }
    }
}
