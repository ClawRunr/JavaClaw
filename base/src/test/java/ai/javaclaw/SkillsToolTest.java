package ai.javaclaw;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The main agent's skills tool exists only when there is a skill, in the workspace or on the configured paths.
 */
class SkillsToolTest {

    @TempDir
    Path workspaceSkills;
    @TempDir
    Path otherSkills;

    @Test
    void withoutSkillsThereIsNoSkillsTool() {
        assertThat(MainChatClientProvider.skillsTool(workspaceSkills, skillPaths())).isEmpty();
    }

    @Test
    void aSkillInTheWorkspaceIsOffered() throws IOException {
        addSkill(workspaceSkills);

        assertOffersGreeting();
    }

    @Test
    void aSkillOnTheConfiguredPathsIsOffered() throws IOException {
        addSkill(otherSkills);

        assertOffersGreeting();
    }

    private void assertOffersGreeting() {
        assertThat(MainChatClientProvider.skillsTool(workspaceSkills, skillPaths())).hasValueSatisfying(tool ->
                assertThat(tool.getToolDefinition().description()).contains("greeting"));
    }

    private List<Resource> skillPaths() {
        return List.of(new FileSystemResource(otherSkills));
    }

    private static void addSkill(Path skills) throws IOException {
        Path skill = Files.createDirectories(skills.resolve("greeting"));
        Files.writeString(skill.resolve("SKILL.md"), "---\nname: greeting\ndescription: Greets the user.\n---\nSay hello.\n");
    }
}
