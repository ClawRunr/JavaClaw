package ai.javaclaw;

import ai.javaclaw.configuration.ConfigurationChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Duration;

@SpringBootApplication
@ImportRuntimeHints(NativeRuntimeHints.class)
public class JavaClawApplication {

    private static final Logger log = LoggerFactory.getLogger(JavaClawApplication.class);

    /**
     * The exit code that asks to start JavaClaw again (EX_TEMPFAIL). The launcher scripts, bootRun and the
     * Docker image start a new process on it, which reads the changed configuration.
     */
    public static final int RESTART_EXIT_CODE = 75;

    /**
     * Set to {@code true} by whatever starts JavaClaw again on {@link #RESTART_EXIT_CODE}: the launcher scripts,
     * bootRun and the Docker image. Without it (the IDE, a plain {@code java -jar}) JavaClaw keeps running.
     */
    static final String SUPERVISED = "JAVACLAW_SUPERVISED";

    public static void main(String[] args) {
        SpringApplication.run(JavaClawApplication.class, args);
    }

    private static void exitForRestart(ConfigurableApplicationContext context) {
        log.info("The configuration changed: exiting with code {} so that JavaClaw starts again", RESTART_EXIT_CODE);
        System.exit(SpringApplication.exit(context, () -> RESTART_EXIT_CODE));
    }

    @Component
    static public class JavaClawApplicationMonitor implements ApplicationRunner {


        private final Environment environment;
        private final RestartDebouncer restartDebouncer;

        @Autowired
        public JavaClawApplicationMonitor(Environment environment, ConfigurableApplicationContext context,
                                          // Not a boolean: an environment variable can be set but empty, which means off
                                          @Value("${" + SUPERVISED + ":false}") String supervised) {
            this(environment, "true".equalsIgnoreCase(supervised), () -> exitForRestart(context), Duration.ofSeconds(2));
        }

        JavaClawApplicationMonitor(Environment environment, boolean supervised, Runnable exitForRestart, Duration delay) {
            this.environment = environment;
            this.restartDebouncer = new RestartDebouncer(delay, supervised ? exitForRestart
                    : () -> log.info("The configuration changed: the new settings apply after JavaClaw is started again"));
        }

        @Override
        public void run(ApplicationArguments args) throws Exception {
            String isConfigured = environment.getProperty("agent.onboarding.completed");
            if (Boolean.parseBoolean(isConfigured)) {
                log.info("JavaClaw is running and waiting for your commands!");
            } else {
                log.info("JavaClaw is waiting to be configured! Navigate to http://localhost:{}/onboarding to start the onboarding wizard", environment.getProperty("local.server.port"));
            }
        }

        @EventListener
        public void on(ConfigurationChangedEvent configurationChangedEvent) {
            // Onboarding publishes several events in a row: exit (or log) once, after the last one
            restartDebouncer.requestRestart();
        }
    }
}
