package ai.javaclaw;

import ai.javaclaw.configuration.ConfigurationManager;
import ai.javaclaw.llm.ChatClientRegistry;
import ai.javaclaw.llm.LlmProviderProperties;
import ai.javaclaw.llm.SubagentStore;
import ai.javaclaw.tasks.TaskManager;
import ai.javaclaw.tools.AgentEnvironment;
import ai.javaclaw.tools.AutoDiscoveredTool;
import ai.javaclaw.tools.CheckListTool;
import ai.javaclaw.tools.McpTool;
import ai.javaclaw.tools.JavaClawTaskTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.agent.common.task.subagent.SubagentType;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springaicommunity.agent.tools.FileSystemTools;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springaicommunity.agent.tools.SmartWebFetchTool;
import org.springaicommunity.agent.tools.task.TaskTool;
import org.springaicommunity.agent.tools.task.claude.ClaudeSubagentReferences;
import org.springaicommunity.agent.tools.task.claude.ClaudeSubagentType;
import org.springaicommunity.agent.utils.Skills;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.toolsearch.ToolSearchToolCallingAdvisor;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Builds the main agent {@link ChatClient} (default provider + all tools, advisors and subagent
 * routing). Built once per context; configuration changes take effect via a full restart.
 */
@Component
@DependsOn({"mcpHeaderCustomizer", "defaultWorkspaceFiles"})
public class MainChatClientProvider {

    private static final Logger log = LoggerFactory.getLogger(MainChatClientProvider.class);
    private static final String DEFAULT = LlmProviderProperties.DEFAULT_PROVIDER_NAME;

    private final ChatClientRegistry registry;
    private final SessionService sessionService;
    private final ToolCallingManager toolCallingManager;
    private final ObjectProvider<ToolSearchToolCallingAdvisor> toolSearchAdvisorProvider;
    private final boolean toolSearchEnabled;
    private final SyncMcpToolCallbackProvider mcpToolProvider;
    private final TaskManager taskManager;
    private final ConfigurationManager configurationManager;
    private final SubagentStore subagentStore;
    private final Set<AutoDiscoveredTool<?>> autoDiscoveredTools;
    private final Resource workspace;
    private final List<Resource> skillPaths;

    private final ChatClient chatClient;

    public MainChatClientProvider(ChatClientRegistry registry,
                                  SessionService sessionService,
                                  ToolCallingManager toolCallingManager,
                                  ObjectProvider<ToolSearchToolCallingAdvisor> toolSearchAdvisorProvider,
                                  @Value("${javaclaw.tools.dynamic-discovery.enabled:true}") boolean toolSearchEnabled,
                                  SyncMcpToolCallbackProvider mcpToolProvider,
                                  TaskManager taskManager,
                                  ConfigurationManager configurationManager,
                                  SubagentStore subagentStore,
                                  Set<AutoDiscoveredTool<?>> autoDiscoveredTools,
                                  @Value("${agent.workspace:Unknown}") Resource workspace,
                                  @Value("${agent.skills.paths}") List<Resource> skillPaths) {
        this.registry = registry;
        this.sessionService = sessionService;
        this.toolCallingManager = toolCallingManager;
        this.toolSearchAdvisorProvider = toolSearchAdvisorProvider;
        this.toolSearchEnabled = toolSearchEnabled;
        this.mcpToolProvider = mcpToolProvider;
        this.taskManager = taskManager;
        this.configurationManager = configurationManager;
        this.subagentStore = subagentStore;
        this.autoDiscoveredTools = autoDiscoveredTools;
        this.workspace = workspace;
        this.skillPaths = skillPaths;
        this.chatClient = build();
    }

    /** The main {@link ChatClient}, built at construction. */
    public ChatClient current() {
        return chatClient;
    }

    private ChatClient build() {
        try {
            ChatClient.Builder builder = registry.builderFor(DEFAULT);

            String agentPrompt = readSystemPrompt();
            AgentEnvironment environment = new AgentEnvironment(workspacePath());
            // One manager for the tool loop and for the allowed calls of a resumed turn, so they run alike
            ToolCallingAdvisor toolCallAdvisor = toolSearchEnabled
                    ? toolSearchAdvisorProvider.getObject()
                    : ToolCallingAdvisor.builder()
                            .toolCallingManager(toolCallingManager)
                            .build();

            List<ToolCallback> tools = tools();

            builder.defaultAdvisors(new SimpleLoggerAdvisor())
                    .defaultSystem(p -> p.text(agentPrompt)
                            .param(AgentEnvironment.ENVIRONMENT_INFO_KEY, environment))
                    .defaultTools(tools.toArray())
                    .defaultAdvisors(toolCallAdvisor)
                    // The turn advisors wrap the tool loop: a call that needs the owner's approval parks
                    // the turn, and a decision resumes it. The memory advisor runs inside the loop, so
                    // every round's tool calls and results are stored. The session id in the tool
                    // context names the session when a call of a denied tool is logged
                    .defaultAdvisors(TurnAdvisors.builder(sessionService)
                            .toolCallingManager(toolCallingManager)
                            .sessionIdInToolContext(true)
                            .build());
            return builder.build();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to build the main chat client", e);
        }
    }

    /** Every tool of the main agent: MCP, skills, JavaClaw's own, the subagent dispatch and the plugins'. */
    private List<ToolCallback> tools() throws IOException {
        List<ToolCallback> tools = new ArrayList<>(List.of(mcpToolProvider.getToolCallbacks()));
        skillsTool(skillsDir(), skillPaths).ifPresent(tools::add);
        tools.addAll(List.of(ToolCallbacks.from(
                JavaClawTaskTool.builder().taskManager(taskManager).build(),
                CheckListTool.builder().build(),
                McpTool.builder().configurationManager(configurationManager).build(),
                fileSystemTools(workspacePath()),
                SmartWebFetchTool.builder(registry.getOrDefault(DEFAULT)).build())));
        ToolCallback subagentTaskTool = buildSubagentTaskTool();
        if (subagentTaskTool != null) {
            tools.add(subagentTaskTool);
        }
        autoDiscoveredTools.forEach(plugin -> plugin.tool().ifPresent(tool -> tools.addAll(List.of(ToolCallbacks.from(tool)))));
        return tools;
    }

    /** The file tools: relative paths are in the workspace, absolute paths can be anywhere. */
    static FileSystemTools fileSystemTools(Path workspace) {
        return FileSystemTools.builder().workingDirectory(workspace).build();
    }

    /** The tool that loads skills, or nothing without any: agent-utils refuses to build it without a skill. */
    static Optional<ToolCallback> skillsTool(Path skillsDir, List<Resource> skillPaths) {
        if (Skills.loadDirectory(skillsDir.toString()).isEmpty() && Skills.loadResources(skillPaths).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(SkillsTool.builder()
                .addSkillsDirectory(skillsDir.toString())
                .addSkillsResources(skillPaths)
                .build());
    }

    /**
     * Builds the agent-utils subagent dispatch tool: a Claude subagent type backed by a per-provider
     * {@link ChatClient.Builder} map, with subagent definitions discovered from
     * {@code workspace/agents/}.
     */
    private ToolCallback buildSubagentTaskTool() {
        Path agentsDir = subagentStore.agentsDirectory();
        if (agentsDir == null) {
            return null;
        }
        try {
            Files.createDirectories(agentsDir);

            // Agents reference their own provider entry by name, so builders are keyed by provider name.
            Map<String, ChatClient.Builder> builders = new LinkedHashMap<>();
            for (String name : registry.availableNames()) {
                builders.put(name, registry.builderFor(name));
            }
            if (builders.isEmpty()) {
                return null;
            }

            return subagentTaskTool(agentsDir, builders, skillsDir());
        } catch (IOException e) {
            log.warn("Failed to build subagent task tool: {}", e.getMessage());
            return null;
        }
    }

    /**
     * The subagent dispatch tool for the subagents defined in {@code agentsDir}. Each subagent runs
     * its own tool loop on a builder of {@code builders}, with agent-utils' own tool-calling
     * manager: nobody can confirm a call there, so the main agent's confirmation policy never
     * applies. The dispatch itself is a call of the main agent and needs confirmation like any other.
     */
    static ToolCallback subagentTaskTool(Path agentsDir, Map<String, ChatClient.Builder> builders, Path skillsDir) {
        SubagentType claudeType = ClaudeSubagentType.builder()
                .chatClientBuilders(builders)
                .skillsDirectories(skillsDir.toString())
                .build();
        return TaskTool.builder()
                .subagentReferences(ClaudeSubagentReferences.fromRootDirectory(agentsDir.toString()))
                .subagentTypes(claudeType)
                .build();
    }

    private String readSystemPrompt() throws IOException {
        Resource agentMd = workspace.createRelative(JavaClawConfiguration.AGENT_MD);
        if (!agentMd.exists()) {
            agentMd = workspace.createRelative("AGENT.md");
        }
        return agentMd.getContentAsString(StandardCharsets.UTF_8) + System.lineSeparator()
                + workspace.createRelative("INFO.md").getContentAsString(StandardCharsets.UTF_8) + System.lineSeparator();
    }

    private Path workspacePath() throws IOException {
        return workspace.getFilePath().toAbsolutePath().normalize();
    }

    private Path skillsDir() throws IOException {
        Path skillsDir = workspace.getFilePath().resolve("skills");
        Files.createDirectories(skillsDir);
        return skillsDir;
    }
}
