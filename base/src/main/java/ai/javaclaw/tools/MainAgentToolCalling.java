package ai.javaclaw.tools;

import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolGrants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.support.ToolDefinitions;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.ClassUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * The main agent's tool calling, shared by its tool loop (the plain one or tool search's) and the
 * turn advisors that run the allowed calls of a resumed turn: one {@link ToolCallingManager} with
 * the {@link ToolApprovalSettings} applied.
 *
 * <p>At startup it checks the settings against the tools the main agent has
 * ({@link #checkToolNames}): a name that matches none is logged as a warning, so a renamed tool
 * cannot quietly slip out of the deny list. A tool that only exists when its plugin (or tool
 * search) is switched on is not warned about while it is off: each such source lists its tool
 * classes, one class name per line, in {@value #OPTIONAL_TOOLS}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ToolApprovalSettings.class)
public class MainAgentToolCalling {

    /** Where a source that adds tools only when it is switched on lists their classes. */
    public static final String OPTIONAL_TOOLS = "META-INF/javaclaw/optional-tools";

    private static final Logger log = LoggerFactory.getLogger(MainAgentToolCalling.class);

    private final ToolApprovalSettings settings;
    private final ToolGrants grants;
    private final ToolCallingManager toolCallingManager;

    public MainAgentToolCalling(ToolApprovalSettings settings, ToolGrants grants, ToolApprovals approvals) {
        this.settings = settings;
        this.grants = grants;
        this.toolCallingManager = new PolicyToolCallingManager(settings, grants, approvals);
    }

    /**
     * The main agent's manager, which decides each call in this order: the deny list, a deny grant,
     * an allow grant, the allow list, and otherwise asks.
     */
    public ToolCallingManager toolCallingManager() {
        return toolCallingManager;
    }

    /**
     * Logs a warning for every name in the allow or deny list, and every tool of an active grant,
     * that matches neither a tool the main agent has nor a tool of a source that is switched off.
     *
     * @param registered the names of the main agent's tools
     * @return the names warned about
     */
    public Set<String> checkToolNames(Collection<String> registered) {
        Set<String> unknownInSettings = new TreeSet<>(settings.names());
        unknownInSettings.removeAll(registered);
        Set<String> unknownGranted = new TreeSet<>(grants.active().stream().map(ToolGrants.Grant::tool).toList());
        unknownGranted.removeAll(registered);
        if (!unknownInSettings.isEmpty() || !unknownGranted.isEmpty()) {
            Set<String> optional = optionalToolNames();
            unknownInSettings.removeAll(optional);
            unknownGranted.removeAll(optional);
        }
        for (String name : unknownInSettings) {
            log.warn("agent.approval names the tool '{}', but the main agent has no tool of that name; the entry has no effect", name);
        }
        for (String name : unknownGranted) {
            log.warn("A tool permission grant is for the tool '{}', but the main agent has no tool of that name; the grant has no effect", name);
        }
        Set<String> unknown = new TreeSet<>(unknownInSettings);
        unknown.addAll(unknownGranted);
        return unknown;
    }

    /** The names of the tools the {@value #OPTIONAL_TOOLS} resources list, switched on or not. */
    private static Set<String> optionalToolNames() {
        Set<String> names = new HashSet<>();
        ClassLoader classLoader = MainAgentToolCalling.class.getClassLoader();
        try {
            Enumeration<URL> resources = classLoader.getResources(OPTIONAL_TOOLS);
            while (resources.hasMoreElements()) {
                for (String className : lines(resources.nextElement())) {
                    names.addAll(toolNames(className, classLoader));
                }
            }
        } catch (IOException e) {
            log.warn("Could not read the optional tools: {}", e.getMessage());
        }
        return names;
    }

    private static Set<String> lines(URL resource) throws IOException {
        Set<String> lines = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(resource.openStream(), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                String trimmed = line.strip();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    lines.add(trimmed);
                }
            }
        }
        return lines;
    }

    private static Set<String> toolNames(String className, ClassLoader classLoader) {
        Set<String> names = new HashSet<>();
        try {
            for (Method method : ClassUtils.forName(className, classLoader).getDeclaredMethods()) {
                if (method.isAnnotationPresent(Tool.class)) {
                    names.add(ToolDefinitions.from(method).name());
                }
            }
        } catch (ClassNotFoundException | LinkageError e) {
            log.debug("Optional tool class {} is not available: {}", className, e.getMessage());
        }
        return names;
    }
}
