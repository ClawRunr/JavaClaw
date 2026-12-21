package ai.javaclaw.tools;

import java.util.Optional;

/**
 * A plugin's tool for the main agent, empty when the plugin is not configured at runtime. The bean
 * exists either way, because a native image decides at build time which beans exist.
 */
public record AutoDiscoveredTool<T>(Optional<T> tool) {

    /** A configured plugin: the agent is offered its tool. */
    public static <T> AutoDiscoveredTool<T> of(T tool) {
        return new AutoDiscoveredTool<>(Optional.of(tool));
    }

    /** A plugin whose settings are missing at runtime: the agent is not offered its tool. */
    public static <T> AutoDiscoveredTool<T> notConfigured() {
        return new AutoDiscoveredTool<>(Optional.empty());
    }
}
