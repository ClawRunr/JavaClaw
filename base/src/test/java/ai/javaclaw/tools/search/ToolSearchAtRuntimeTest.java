package ai.javaclaw.tools.search;

import ai.javaclaw.MainChatClientProvider;
import ai.javaclaw.configuration.ConfigurationManager;
import ai.javaclaw.llm.ChatClientRegistry;
import ai.javaclaw.llm.SubagentStore;
import ai.javaclaw.tasks.TaskManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tool search's beans always exist; the main agent creates them, and with them the Lucene index, only when
 * {@code javaclaw.tools.dynamic-discovery.enabled} is on when the app starts.
 */
class ToolSearchAtRuntimeTest {

    @TempDir
    Path workspace;

    private ApplicationContextRunner contextRunner() throws IOException {
        Files.writeString(workspace.resolve("AGENT.md"), "You are a test agent.");
        Files.writeString(workspace.resolve("INFO.md"), "Test environment.");
        Path skill = Files.createDirectories(workspace.resolve("skills/test"));
        Files.writeString(skill.resolve("SKILL.md"), "---\nname: test\ndescription: A test skill\n---\nDo nothing.\n");
        ChatClientRegistry registry = mock(ChatClientRegistry.class);
        when(registry.builderFor(anyString())).thenAnswer(_ -> ChatClient.builder(mock(ChatModel.class)));
        when(registry.getOrDefault(anyString())).thenReturn(ChatClient.create(mock(ChatModel.class)));
        SyncMcpToolCallbackProvider mcpTools = mock(SyncMcpToolCallbackProvider.class);
        when(mcpTools.getToolCallbacks()).thenReturn(new ToolCallback[0]);

        return new ApplicationContextRunner()
                .withUserConfiguration(DynamicToolDiscoveryConfiguration.class)
                .withPropertyValues("agent.workspace=file:" + workspace + "/", "agent.skills.paths=file:" + workspace + "/skills/")
                .withBean("mcpHeaderCustomizer", Object.class, Object::new)
                .withBean("defaultWorkspaceFiles", Object.class, Object::new)
                .withBean(ChatClientRegistry.class, () -> registry)
                .withBean(SyncMcpToolCallbackProvider.class, () -> mcpTools)
                .withBean(SessionService.class, () -> DefaultSessionService.builder()
                        .sessionRepository(InMemorySessionRepository.builder().build()).build())
                .withBean(ToolCallingManager.class, () -> ToolCallingManager.builder().build())
                .withBean(TaskManager.class, () -> mock(TaskManager.class))
                .withBean(ConfigurationManager.class, () -> mock(ConfigurationManager.class))
                .withBean(SubagentStore.class, () -> mock(SubagentStore.class))
                .withBean(MainChatClientProvider.class);
    }

    @Test
    void whenToolSearchIsOnTheMainAgentCreatesTheIndexAndTheAdvisor() throws IOException {
        contextRunner()
                .withPropertyValues("javaclaw.tools.dynamic-discovery.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeanFactory().containsSingleton("toolIndex")).isTrue();
                    assertThat(context.getBeanFactory().containsSingleton("toolSearchToolCallingAdvisor")).isTrue();
                });
    }

    @Test
    void whenToolSearchIsOffTheIndexAndTheAdvisorAreNeverCreated() throws IOException {
        contextRunner()
                .withPropertyValues("javaclaw.tools.dynamic-discovery.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeanFactory().containsBeanDefinition("toolIndex")).isTrue();
                    assertThat(context.getBeanFactory().containsSingleton("toolIndex")).isFalse();
                    assertThat(context.getBeanFactory().containsSingleton("toolSearchToolCallingAdvisor")).isFalse();
                });
    }

    @Test
    void whenTheSettingIsMissingToolSearchIsOn() throws IOException {
        contextRunner()
                .run(context -> assertThat(context.getBeanFactory().containsSingleton("toolIndex")).isTrue());
    }
}
