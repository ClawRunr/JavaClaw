package ai.javaclaw;

import ai.javaclaw.tools.AgentEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.agent.tools.FileSystemTools;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The main agent works in the workspace, wherever JavaClaw was started, and is not confined to it.
 */
class WorkingDirectoryTest {

    @TempDir
    Path workspace;
    @TempDir
    Path elsewhere;

    @Test
    void aRelativePathIsInTheWorkspace() {
        FileSystemTools tools = MainChatClientProvider.fileSystemTools(workspace);

        tools.write("notes.md", "remember this");

        assertThat(workspace.resolve("notes.md")).hasContent("remember this");
        assertThat(tools.read("notes.md", null, null)).contains("remember this");
    }

    @Test
    void anAbsolutePathOutsideTheWorkspaceStillWorks() {
        FileSystemTools tools = MainChatClientProvider.fileSystemTools(workspace);
        Path file = elsewhere.resolve("notes.md");

        tools.write(file.toString(), "remember this");

        assertThat(file).hasContent("remember this");
        assertThat(tools.read(file.toString(), null, null)).contains("remember this");
    }

    @Test
    void theEnvironmentNamesTheWorkspaceAsWorkingDirectory() {
        assertThat(new AgentEnvironment(workspace).toString())
                .contains("Working directory: " + workspace + System.lineSeparator())
                .doesNotContain("git repo");
    }
}
