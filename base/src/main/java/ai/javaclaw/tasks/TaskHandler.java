package ai.javaclaw.tasks;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.agent.SessionKind;
import ai.javaclaw.channels.Channel;
import ai.javaclaw.channels.ChannelRegistry;
import org.jobrunr.jobs.annotations.Job;
import org.jobrunr.jobs.context.JobRunrDashboardLogger;
import org.jobrunr.jobs.lambdas.JobRequest;
import org.jobrunr.jobs.lambdas.JobRequestHandler;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import static ai.javaclaw.tasks.Task.Status.awaiting_human_input;
import static ai.javaclaw.tasks.Task.Status.completed;
import static java.util.Optional.ofNullable;

@Component
// Both are read from JSON: the agent's answer, and the job JobRunr stores. The native image needs their record
// components for that
@RegisterReflectionForBinding({TaskHandler.TaskResult.class, TaskHandler.ExecuteTask.class})
public class TaskHandler implements JobRequestHandler<TaskHandler.ExecuteTask> {

    private static final Logger LOGGER = new JobRunrDashboardLogger(LoggerFactory.getLogger(TaskHandler.class));

    private final Agent agent;
    private final TaskRepository taskRepository;
    private final ChannelRegistry channelRegistry;

    public TaskHandler(Agent agent, TaskRepository taskRepository, ChannelRegistry channelRegistry) {
        this.agent = agent;
        this.taskRepository = taskRepository;
        this.channelRegistry = channelRegistry;
    }

    /** The job that runs a task. */
    public record ExecuteTask(String taskId) implements JobRequest {

        @Override
        public Class<TaskHandler> getJobRequestHandler() {
            return TaskHandler.class;
        }

        /** The job's name in the JobRunr dashboard (the {@code %0} of {@link #run}), as for the earlier jobs. */
        @Override
        public String toString() {
            return taskId;
        }
    }

    @Override
    @Job(name = "%0", retries = 3)
    public void run(ExecuteTask request) {
        executeTask(request.taskId());
    }

    /** Also run directly by jobs that were queued before tasks became {@link ExecuteTask} jobs. */
    @Job(name = "%0", retries = 3)
    public void executeTask(String taskId) {
        Task task = taskRepository.getTaskById(taskId);

        if (!Task.Status.todo.equals(task.getStatus())) {
            throw new IllegalStateException("Cannot handle task '" + task.getName() + "' with status " + task.getStatus() + ". Only tasks that have status todo can be run");
        }

        Task inProgress = taskRepository.save(task.withStatus(Task.Status.in_progress));
        try {
            LOGGER.info("Starting task: {}", task.getName());
            String agentInput = formatTaskForAgent(inProgress);
            TaskResult result = agent.prompt(new AgentRequest(ConversationKey.task(taskId), SessionKind.TASK, SessionChannel.INTERNAL, agentInput),
                    TaskResult.class);
            taskRepository.save(inProgress.withFeedback(result.feedback()).withStatus(result.newStatus()));
            notifyUser(task.getName(), result);
            LOGGER.info("Finished task: {} with status {}", task.getName(), result.newStatus());
        } catch (Exception e) {
            taskRepository.save(inProgress.withStatus(Task.Status.todo));
            throw e;
        }
    }

    // TODO: currently we lose the conversationId when moving to a channel. Should channel registry track this?
    private void notifyUser(String taskName, TaskResult result) {
        try {
            Channel channel = channelRegistry.getLatestChannel();
            ofNullable(channel).ifPresent(c -> {
                if (completed == result.newStatus) {
                    channel.sendMessage("📋 Task '%s' completed:\n%s".formatted(taskName, result.feedback()));
                } else if (awaiting_human_input == result.newStatus) {
                    channel.sendMessage("📋 Task '%s' is waiting for your input:\n%s".formatted(taskName, result.feedback()));
                }
            });
        } catch (Exception e) {
            LOGGER.warn("Failed to notify user about task '{}': {}", taskName, e.getMessage());
        }
    }

    private String formatTaskForAgent(Task task) {
        return String.format("""
                Handle the following task and report the new status ('completed' or 'awaiting_human_input') with the feedback what was done
                Task '%s': %s
                """, task.getName(), task.getDescription());
    }

    public record TaskResult(Task.Status newStatus, String feedback) {}
}
