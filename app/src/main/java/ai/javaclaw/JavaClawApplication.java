package ai.javaclaw;

import ai.javaclaw.configuration.ConfigurationChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Duration;

@SpringBootApplication
public class JavaClawApplication {

    private static final Logger log = LoggerFactory.getLogger(JavaClawApplication.class);
    private static volatile ConfigurableApplicationContext applicationContext;
    // Static, so it outlives the context it restarts
    private static final RestartDebouncer restartDebouncer = new RestartDebouncer(Duration.ofSeconds(2), JavaClawApplication::restart);

    public static void main(String[] args) {
        applicationContext = SpringApplication.run(JavaClawApplication.class, args);
    }

    private static void restart() {
        ApplicationArguments args = applicationContext.getBean(ApplicationArguments.class);
        applicationContext.close();
        applicationContext = SpringApplication.run(JavaClawApplication.class, args.getSourceArgs());
    }

    @Component
    static public class JavaClawApplicationMonitor implements ApplicationRunner {


        private final Environment environment;

        public JavaClawApplicationMonitor(Environment environment) {
            this.environment = environment;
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
            // Onboarding publishes several events in a row: restart once, after the last one
            restartDebouncer.requestRestart();
        }
    }
}
