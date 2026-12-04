package ai.javaclaw.tools;

import ai.javaclaw.tasks.TaskManager;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class JavaClawTaskToolTest {

    @Test
    void toolInputSchemasUseTheRealParameterNames() {
        JavaClawTaskTool tool = new JavaClawTaskTool(mock(TaskManager.class), mock(JavaClawTaskTool.TaskEventHandler.class));

        Map<String, String> schemas = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(tool).build().getToolCallbacks())
                .collect(Collectors.toMap(c -> c.getToolDefinition().name(), c -> c.getToolDefinition().inputSchema()));

        assertThat(schemas.get("createTask")).contains("\"name\"", "\"description\"");
        assertThat(schemas.get("scheduleTask")).contains("\"executionTime\"", "\"name\"", "\"description\"");
        assertThat(schemas.get("scheduleRecurringTask")).contains("\"cronExpression\"", "\"name\"", "\"description\"");
        assertThat(schemas.get("deleteRecurringTask")).contains("\"name\"");
        assertThat(schemas.values()).allSatisfy(schema -> assertThat(schema).doesNotContainPattern("\"arg\\d+\""));
    }
}
