package ai.javaclaw.tasks;

import org.jobrunr.jobs.annotations.Job;
import org.jobrunr.jobs.context.JobRunrDashboardLogger;
import org.jobrunr.jobs.lambdas.JobRequest;
import org.jobrunr.jobs.lambdas.JobRequestHandler;
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
// JobRunr stores the job as JSON; the native image needs the record components to read it back
@RegisterReflectionForBinding(RecurringTaskHandler.ExecuteRecurringTask.class)
public class RecurringTaskHandler implements JobRequestHandler<RecurringTaskHandler.ExecuteRecurringTask> {

    private static final Logger LOGGER = new JobRunrDashboardLogger(LoggerFactory.getLogger(RecurringTaskHandler.class));

    private final TaskManager taskManager;
    private final TaskRepository taskRepository;

    public RecurringTaskHandler(TaskManager taskManager, TaskRepository taskRepository) {
        this.taskManager = taskManager;
        this.taskRepository = taskRepository;
    }

    /** The recurring job that creates a task from a recurring task. */
    public record ExecuteRecurringTask(String recurringTaskId) implements JobRequest {

        @Override
        public Class<RecurringTaskHandler> getJobRequestHandler() {
            return RecurringTaskHandler.class;
        }

        /** Shown in the job's name in the JobRunr dashboard (the {@code %0} of {@link #run}), as for the earlier jobs. */
        @Override
        public String toString() {
            return recurringTaskId;
        }
    }

    @Override
    @Job(name = "Recurring task '%0'", retries = 3)
    public void run(ExecuteRecurringTask request) {
        executeTask(request.recurringTaskId());
    }

    /** Also run directly by recurring jobs that were scheduled before they became {@link ExecuteRecurringTask} jobs. */
    @Job(name = "Recurring task '%0'", retries = 3)
    public void executeTask(String recurringTaskId) {
        RecurringTask recurringTask = taskRepository.getRecurringTaskById(recurringTaskId);
        taskManager.createTaskFromRecurringTask(recurringTask);
    }
}
