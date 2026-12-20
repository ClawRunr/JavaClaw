package ai.javaclaw;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class ServerAddressTest {

    @Test
    void webChatListensOnLoopbackByDefault() throws IOException {
        var sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"));

        assertThat(sources.getFirst().getProperty("server.address")).hasToString("127.0.0.1");
    }
}
