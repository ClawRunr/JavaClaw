package ai.javaclaw;

import ai.javaclaw.agent.AgentEvent;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.DefaultAgent;
import ai.javaclaw.agent.PendingToolCall;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.agent.SessionKind;
import ai.javaclaw.agent.ToolApprovalOutcome;
import ai.javaclaw.agent.ToolDecision;
import ai.javaclaw.agent.ToolThenAnswerModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The subagent dispatch tool as {@link MainChatClientProvider} builds it, on the main agent with tool
 * approval: dispatching needs the owner's approval like any other call, but the subagent's own tool
 * calls run in its own loop, where nobody can confirm, and never park.
 */
class SubagentToolApprovalTest {

    @TempDir
    Path workspace;

    @Test
    void theTaskToolAsksButTheSubagentsOwnToolCallsRunWithoutParking() throws IOException {
        Path agents = Files.createDirectories(workspace.resolve("agents"));
        Files.writeString(agents.resolve("helper.md"), """
                ---
                name: helper
                description: Lists files
                ---
                List the files you are asked for.""");
        Path skills = Files.createDirectories(workspace.resolve("skills"));
        ToolThenAnswerModel subagentModel = new ToolThenAnswerModel("Glob",
                "{\"pattern\":\"*.md\",\"path\":\"" + agents.toString().replace("\\", "\\\\") + "\"}");
        ToolThenAnswerModel mainModel = new ToolThenAnswerModel("Task",
                "{\"description\":\"List agents\",\"prompt\":\"List the agent files\",\"subagent_type\":\"helper\"}");

        InMemorySessionRepository repository = InMemorySessionRepository.builder().build();
        SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        ChatSessions chatSessions = new ChatSessions(sessions, repository);
        DefaultAgent agent = ApprovingAgents.agent(mainModel, sessions, chatSessions, List.of(
                MainChatClientProvider.subagentTaskTool(agents, Map.of("default", ChatClient.builder(subagentModel)), skills)));
        String sessionId = chatSessions.create(ConversationKey.web(), SessionKind.CHAT, SessionChannel.WEB, "Agents");
        List<AgentEvent> events = new ArrayList<>();

        agent.respondTo(AgentRequest.chat(ConversationKey.web(), sessionId, SessionChannel.WEB, "Which agents?").askingTheOwner(),
                events::add);

        // Dispatching to the subagent waits for the owner
        assertThat(events).contains(new AgentEvent.AwaitingApproval(List.of(new PendingToolCall("call-1", "Task",
                "{\"description\":\"List agents\",\"prompt\":\"List the agent files\",\"subagent_type\":\"helper\"}", null)), false));
        assertThat(subagentModel.prompts).isEmpty();

        events.clear();
        agent.decide(ConversationKey.web(), sessionId, "call-1", ToolDecision.ALLOW_ONCE, false, events::add);

        // The subagent asked for Glob and got its result in the same loop, without a pause
        assertThat(subagentModel.prompts).hasSize(2);
        assertThat(subagentModel.prompts.getLast().getInstructions().getLast()).isInstanceOf(ToolResponseMessage.class);
        assertThat(subagentModel.resultSeen("call-1")).contains("helper.md");
        assertThat(events).first().isEqualTo(new AgentEvent.Decided("call-1", "Task", ToolApprovalOutcome.ALLOWED, true));
        assertThat(events).doesNotHaveAnyElementsOfTypes(AgentEvent.AwaitingApproval.class);
        assertThat(events).last().isEqualTo(new AgentEvent.Done());
        assertThat(mainModel.resultSeen("call-1")).contains("helper.md");
    }
}
